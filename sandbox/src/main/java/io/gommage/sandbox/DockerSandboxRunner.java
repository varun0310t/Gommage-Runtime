package io.gommage.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.WaitContainerResultCallback;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Volume;
import io.gommage.sandbox.SandboxProperties.Language;
import io.gommage.sandbox.SandboxResult.Outcome;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The job's command also runs under timeout, so its container stops by itself a little after the
 * worker would have stopped it, even when that worker is gone.
 *
 * <p>A worker that starts again after a crash finds what it left behind by its own id, through the
 * container label and the folder name, even for a job whose row says it has ended, such as one
 * cancelled just as the worker died.
 */
public final class DockerSandboxRunner implements SandboxRunner {

    public static final String JOB_ID_LABEL = "gommage.job-id";

    private static final Logger log = LoggerFactory.getLogger(DockerSandboxRunner.class);

    private static final String STDIN_FILE = "stdin";

    /** What a process killed by SIGKILL exits with: 128 plus the signal number, 9. */
    private static final int EXIT_CODE_SIGKILL = 137;

    private static final int OUTPUT_DRAIN_SECONDS = 5;

    /**
     * Well after the worker's own stop: a job stopped this way exits with 137 too, so if it came
     * first, a job that ran too long would be reported as out of memory.
     */
    private static final int SELF_STOP_AFTER_LIMIT_SECONDS = 10;

    private final DockerClient docker;
    private final SandboxProperties properties;

    /** A job's flag turns true when it is cancelled. */
    private final Map<UUID, AtomicBoolean> running = new ConcurrentHashMap<>();

    public DockerSandboxRunner(DockerClient docker, SandboxProperties properties) {
        this.docker = docker;
        this.properties = properties;
    }

    @Override
    public SandboxResult run(JobSpec spec, OutputListener listener) throws SandboxException {
        Language language = properties.languages().get(spec.language());
        if (language == null) {
            throw new SandboxException("No runtime is configured for language '" + spec.language() + "'");
        }
        Path jobDir = workerDir(spec.workerId()).resolve(spec.jobId().toString());
        String containerId = null;
        AtomicBoolean cancelled = new AtomicBoolean();
        running.put(spec.jobId(), cancelled);
        try {
            writeJobFiles(jobDir, language, spec);
            containerId = createContainer(spec, language, jobDir);
            if (cancelled.get()) {
                // Cancelled before the container was started. kill() found it not running and
                // left it alone, so it must not be started now.
                return new SandboxResult(Outcome.CANCELLED, -1, "", "", false, 0);
            }

            long startedAt = System.nanoTime();
            docker.startContainerCmd(containerId).exec();
            boolean timedOut;
            try (OutputCollector output = new OutputCollector(properties.outputLimitBytes(), listener);
                    WaitContainerResultCallback exit = new WaitContainerResultCallback()) {
                docker.logContainerCmd(containerId)
                        .withStdOut(true)
                        .withStdErr(true)
                        .withFollowStream(true)
                        .exec(output);
                docker.waitContainerCmd(containerId).exec(exit);

                timedOut = !exit.awaitCompletion(spec.timeoutSec(), TimeUnit.SECONDS);
                if (timedOut) {
                    kill(containerId);
                }
                long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
                // The log stream ends by itself once the container has stopped.
                output.awaitCompletion(OUTPUT_DRAIN_SECONDS, TimeUnit.SECONDS);

                InspectContainerResponse.ContainerState state =
                        docker.inspectContainerCmd(containerId).exec().getState();
                int exitCode = state.getExitCodeLong() == null ? -1 : state.getExitCodeLong().intValue();
                Outcome outcome;
                if (cancelled.get()) {
                    outcome = Outcome.CANCELLED;
                } else if (timedOut) {
                    outcome = Outcome.TIMED_OUT;
                } else {
                    outcome = killedForMemory(state, exitCode) ? Outcome.OOM_KILLED : Outcome.EXITED;
                }
                return new SandboxResult(
                        outcome, exitCode, output.stdout(), output.stderr(), output.truncated(), durationMs);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxException("Interrupted while running job " + spec.jobId(), e);
        } catch (NotFoundException e) {
            throw new SandboxException(
                    "Docker could not find what job " + spec.jobId() + " needs. Is the image '"
                            + language.image() + "' built? " + e.getMessage(),
                    e);
        } catch (IOException | RuntimeException e) {
            throw new SandboxException("Could not run job " + spec.jobId() + ": " + e.getMessage(), e);
        } finally {
            running.remove(spec.jobId());
            // An interrupted thread cannot talk to Docker: the call fails at once. The cleanup has
            // to happen anyway, so the interrupt is set aside for its duration and restored after.
            boolean interrupted = Thread.interrupted();
            try {
                if (containerId != null) {
                    removeContainer(containerId);
                }
                deleteJobDir(jobDir);
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /**
     * Docker's OOMKilled flag is not enough: on some hosts the container is reported as stopped
     * before Docker learns of the kill. So a SIGKILL that was not the timeout or a cancel counts
     * too: in its own process namespace, only the kernel can send it one. Code that kills itself
     * with SIGKILL is reported as out of memory as well.
     */
    private static boolean killedForMemory(InspectContainerResponse.ContainerState state, int exitCode) {
        return Boolean.TRUE.equals(state.getOOMKilled()) || exitCode == EXIT_CODE_SIGKILL;
    }

    @Override
    public boolean kill(UUID jobId) {
        AtomicBoolean cancelled = running.get(jobId);
        if (cancelled == null) {
            return false;
        }
        // Set before the container is killed, so run() sees the flag when it sees the exit.
        cancelled.set(true);
        try {
            for (Container container : containersOf(jobId)) {
                kill(container.getId());
            }
        } catch (RuntimeException e) {
            log.warn("Could not kill the container of job {}. It stops at its time limit.", jobId, e);
        }
        return true;
    }

    @Override
    public Set<UUID> removeLeftovers(String workerId) {
        Path workerDir = workerDir(workerId);
        Set<UUID> removed = new HashSet<>();
        // Both labels: the worker's session containers carry its id too, and they are not this
        // runner's to remove.
        List<Container> containers = docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(List.of(WorkerIds.LABEL + "=" + workerId, JOB_ID_LABEL))
                .exec();
        for (Container container : containers) {
            String label = container.getLabels() == null ? null : container.getLabels().get(JOB_ID_LABEL);
            removeContainer(container.getId());
            if (label == null) {
                continue;
            }
            try {
                removed.add(UUID.fromString(label));
            } catch (IllegalArgumentException e) {
                log.warn("Removed container {} with a job label that is not an id: {}", container.getId(), label);
            }
        }
        // All of them at once, so also the folders of jobs whose containers are gone already.
        deleteJobDir(workerDir);
        return removed;
    }

    private List<Container> containersOf(UUID jobId) {
        return docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(JOB_ID_LABEL, jobId.toString()))
                .exec();
    }

    private Path workerDir(String workerId) {
        return properties.jobsDir().resolve("jobs").resolve(WorkerIds.checked(workerId));
    }

    private static void writeJobFiles(Path jobDir, Language language, JobSpec spec) throws IOException {
        HostFiles.createReadableDir(jobDir);
        HostFiles.writeReadableFile(jobDir.resolve(language.file()), spec.code());
        HostFiles.writeReadableFile(jobDir.resolve(STDIN_FILE), spec.stdin() == null ? "" : spec.stdin());
    }

    private String createContainer(JobSpec spec, Language language, Path jobDir) {
        HostConfig hostConfig = ContainerRestrictions.hostConfig(
                        properties,
                        spec.cpuMillicores(),
                        spec.memoryMb(),
                        properties.pidsLimit(),
                        ContainerRestrictions.NO_NETWORK)
                .withTmpFs(Map.of("/tmp", "rw,size=" + properties.tmpfsMb() + "m"))
                .withBinds(new Bind(jobDir.toString(), new Volume("/job"), AccessMode.ro))
                // As for sessions: Docker's init runs as PID 1 and cleans up the processes that
                // end, which a job's own code does not do. timeout and the job run under it.
                .withInit(true);

        return docker.createContainerCmd(language.image())
                .withCmd(command(language, spec.timeoutSec()))
                .withUser(ContainerRestrictions.UNPRIVILEGED_USER)
                .withLabels(Map.of(JOB_ID_LABEL, spec.jobId().toString(), WorkerIds.LABEL, spec.workerId()))
                .withHostConfig(hostConfig)
                .exec()
                .getId();
    }

    /** timeout kills the command and everything it started. */
    private static List<String> command(Language language, int timeoutSec) {
        List<String> command = new ArrayList<>(List.of(
                "timeout", "-s", "KILL", Integer.toString(timeoutSec + SELF_STOP_AFTER_LIMIT_SECONDS)));
        command.addAll(language.command());
        return command;
    }

    private void kill(String containerId) {
        try {
            docker.killContainerCmd(containerId).exec();
        } catch (ConflictException | NotFoundException e) {
            // It stopped by itself between the timeout and the kill.
        }
    }

    private void removeContainer(String containerId) {
        try {
            docker.removeContainerCmd(containerId).withForce(true).withRemoveVolumes(true).exec();
        } catch (NotFoundException e) {
            // Already gone.
        } catch (RuntimeException e) {
            log.warn("Could not remove container {}", containerId, e);
        }
    }

    private static void deleteJobDir(Path jobDir) {
        HostFiles.deleteTree(jobDir);
    }
}
