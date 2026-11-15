package io.gommage.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.command.WaitContainerResultCallback;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.LogConfig;
import com.github.dockerjava.api.model.Ulimit;
import com.github.dockerjava.api.model.Volume;
import io.gommage.sandbox.SandboxProperties.Language;
import io.gommage.sandbox.SandboxResult.Outcome;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs each job in its own Docker container, which is created for the job and removed afterwards.
 *
 * <p>The container gets no network, a read-only filesystem with a small writable /tmp, no Linux
 * capabilities, an unprivileged user, and limits on memory, CPU, processes and open files. The
 * job's code reaches it through a read-only mount of the job's folder at /job.
 */
public final class DockerSandboxRunner implements SandboxRunner {

    /** Label on every job container, holding the job id. Lets leftovers be found and removed. */
    public static final String JOB_ID_LABEL = "gommage.job-id";

    private static final Logger log = LoggerFactory.getLogger(DockerSandboxRunner.class);

    /** "nobody". Also the image's default; set again here so the image cannot weaken it. */
    private static final String UNPRIVILEGED_USER = "65534:65534";

    private static final String STDIN_FILE = "stdin";

    /** What a process killed by SIGKILL exits with: 128 plus the signal number, 9. */
    private static final int EXIT_CODE_SIGKILL = 137;

    /** How long to wait, after the container has stopped, for the last of its output. */
    private static final int OUTPUT_DRAIN_SECONDS = 5;

    private final DockerClient docker;
    private final SandboxProperties properties;

    /** The jobs inside {@link #run} right now. A job's flag turns true when it is cancelled. */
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
        Path jobDir = jobDir(spec.jobId());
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
     * Whether the kernel killed the job for going over its memory limit.
     *
     * <p>Docker's own OOMKilled flag is not enough: Docker learns of the kill through a separate
     * event, and on some hosts the container is reported as stopped before that event arrives,
     * so the flag is still false. The exit code fills the gap. A job that was not stopped by the
     * timeout or a cancel and still died of SIGKILL was killed by the kernel, because the job runs in its own
     * process namespace and nothing else can signal it. The one exception is code that sends
     * SIGKILL to itself, which is then reported as out of memory too.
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
    public void cleanUp(UUID jobId) {
        try {
            for (Container container : containersOf(jobId)) {
                removeContainer(container.getId());
            }
        } catch (RuntimeException e) {
            log.warn("Could not look for leftover containers of job {}", jobId, e);
        }
        deleteJobDir(jobDir(jobId));
    }

    private List<Container> containersOf(UUID jobId) {
        return docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(JOB_ID_LABEL, jobId.toString()))
                .exec();
    }

    private Path jobDir(UUID jobId) {
        return properties.jobsDir().resolve(jobId.toString());
    }

    /**
     * Writes the code and the stdin text into the job's folder. The permissions are set by hand
     * because the container's user is not the user of this process and must still be able to read
     * the files, whatever the umask of this process is.
     */
    private static void writeJobFiles(Path jobDir, Language language, JobSpec spec) throws IOException {
        Files.createDirectories(jobDir);
        Files.setPosixFilePermissions(jobDir, PosixFilePermissions.fromString("rwxr-xr-x"));
        writeReadableFile(jobDir.resolve(language.file()), spec.code());
        writeReadableFile(jobDir.resolve(STDIN_FILE), spec.stdin() == null ? "" : spec.stdin());
    }

    private static void writeReadableFile(Path file, String content) throws IOException {
        Files.writeString(file, content, StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
    }

    private String createContainer(JobSpec spec, Language language, Path jobDir) {
        long memoryBytes = spec.memoryMb() * 1024L * 1024L;
        HostConfig hostConfig = HostConfig.newHostConfig()
                .withMemory(memoryBytes)
                // Memory plus swap. Equal to the memory limit, so the job gets no swap at all.
                .withMemorySwap(memoryBytes)
                // Docker counts CPU in billionths of a core.
                .withNanoCPUs(spec.cpuMillicores() * 1_000_000L)
                .withPidsLimit((long) properties.pidsLimit())
                .withUlimits(List.of(new Ulimit("nofile", (long) properties.openFilesLimit(), (long)
                        properties.openFilesLimit())))
                .withNetworkMode("none")
                .withReadonlyRootfs(true)
                .withTmpFs(Map.of("/tmp", "rw,size=" + properties.tmpfsMb() + "m"))
                .withBinds(new Bind(jobDir.toString(), new Volume("/job"), AccessMode.ro))
                .withCapDrop(Capability.ALL)
                .withSecurityOpts(List.of("no-new-privileges"))
                // Docker keeps a copy of the output on disk. Without a cap, a job that prints
                // without end would fill the disk, even though only the first part is kept here.
                .withLogConfig(new LogConfig(
                        LogConfig.LoggingType.JSON_FILE, Map.of("max-size", "8m", "max-file", "1")));

        return docker.createContainerCmd(language.image())
                .withCmd(language.command())
                .withUser(UNPRIVILEGED_USER)
                .withLabels(Map.of(JOB_ID_LABEL, spec.jobId().toString()))
                .withHostConfig(hostConfig)
                .exec()
                .getId();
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
        if (!Files.exists(jobDir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(jobDir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.delete(path);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } catch (IOException | UncheckedIOException e) {
            log.warn("Could not delete job folder {}", jobDir, e);
        }
    }
}
