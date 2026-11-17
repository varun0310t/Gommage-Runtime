package io.gommage.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectExecResponse;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Volume;
import io.gommage.sandbox.SandboxProperties.Environment;
import io.gommage.sandbox.SandboxProperties.ExecKind;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs each session in a Docker container that stays up between execs. Each exec is a
 * {@code docker exec} into that container.
 *
 * <p>The container has the same restrictions as a job container. On top of that:
 *
 * <ul>
 *   <li>/workspace is a writable folder held in memory, the working directory of every exec. This
 *       is where files carry over from one exec to the next.
 *   <li>/exec is the session's folder on the host, mounted read-only. The code and stdin of each
 *       exec are written there before it runs, as for jobs.
 *   <li>The container's main process is {@code sleep}, run under a small init process that
 *       cleans up finished background processes. When the sleep ends, the container stops and
 *       Docker removes it by itself. So a session's container cannot outlive its lifetime, even
 *       when the worker that started it is gone.
 *   <li>Every exec runs under {@code timeout}, so it is stopped inside the container at its time
 *       limit, together with everything it started.
 * </ul>
 */
public final class DockerSessionSandbox implements SessionSandbox {

    /** Label on every session container, holding the session id. */
    public static final String SESSION_ID_LABEL = "gommage.session-id";

    /** Label on every session container, holding the id of the worker that started it. */
    public static final String WORKER_ID_LABEL = "gommage.worker-id";

    private static final String WORKSPACE = "/workspace";
    private static final String EXEC_DIR = "/exec";

    /** What a process killed by SIGKILL exits with: 128 plus the signal number, 9. */
    private static final int EXIT_CODE_SIGKILL = 137;

    /** How often a running exec is checked on. */
    private static final long POLL_MILLIS = 50;

    /**
     * How long past its time limit an exec may still be running before it is given up on. The
     * timeout inside the container normally stops it right at the limit.
     */
    private static final int STOP_GRACE_SECONDS = 5;

    /** How long to wait, after an exec has ended, for the last of its output. */
    private static final long OUTPUT_DRAIN_MILLIS = 1000;

    private static final Logger log = LoggerFactory.getLogger(DockerSessionSandbox.class);

    private final DockerClient docker;
    private final SandboxProperties properties;

    /** The sessions this sandbox started and has not destroyed. */
    private final Map<UUID, Running> sessions = new ConcurrentHashMap<>();

    private record Running(String containerId, String environmentName, Environment environment) {
    }

    public DockerSessionSandbox(DockerClient docker, SandboxProperties properties) {
        this.docker = docker;
        this.properties = properties;
    }

    @Override
    public String start(SessionSpec spec) throws SandboxException {
        Environment environment = properties.sessions().environments().get(spec.environment());
        if (environment == null) {
            throw new SandboxException("No session environment named '" + spec.environment() + "' is configured");
        }
        Path dir = sessionDir(spec.sessionId());
        String containerId = null;
        try {
            HostFiles.createReadableDir(dir);
            HostConfig hostConfig = ContainerRestrictions.hostConfig(properties, spec.cpuMillicores(), spec.memoryMb())
                    .withTmpFs(Map.of(
                            "/tmp", "rw,size=" + properties.tmpfsMb() + "m",
                            // Owned by the container's user, the only one who may write there.
                            WORKSPACE, "rw,size=" + properties.sessions().workspaceMb() + "m,uid=65534,gid=65534,mode=0755"))
                    .withBinds(new Bind(dir.toString(), new Volume(EXEC_DIR), AccessMode.ro))
                    // Without an init process, background processes that end would stay behind as
                    // zombies and use up the process limit.
                    .withInit(true)
                    .withAutoRemove(true);
            containerId = docker.createContainerCmd(environment.image())
                    .withCmd("sleep", Integer.toString(spec.lifetimeSec()))
                    .withUser(ContainerRestrictions.UNPRIVILEGED_USER)
                    .withWorkingDir(WORKSPACE)
                    .withLabels(Map.of(
                            SESSION_ID_LABEL, spec.sessionId().toString(),
                            WORKER_ID_LABEL, spec.workerId()))
                    .withHostConfig(hostConfig)
                    .exec()
                    .getId();
            docker.startContainerCmd(containerId).exec();
            sessions.put(spec.sessionId(), new Running(containerId, spec.environment(), environment));
            return containerId;
        } catch (NotFoundException e) {
            discard(containerId, dir);
            throw new SandboxException(
                    "Docker could not find what session " + spec.sessionId() + " needs. Is the image '"
                            + environment.image() + "' built? " + e.getMessage(),
                    e);
        } catch (IOException | RuntimeException e) {
            discard(containerId, dir);
            throw new SandboxException("Could not start session " + spec.sessionId() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public SandboxResult exec(UUID sessionId, ExecSpec spec, OutputListener listener) throws SandboxException {
        Running session = sessions.get(sessionId);
        if (session == null) {
            throw new SandboxException("Session " + sessionId + " is not running here");
        }
        ExecKind kind = session.environment().execKinds().get(spec.kind());
        if (kind == null) {
            throw new SandboxException(
                    "Environment '" + session.environmentName() + "' has no exec kind '" + spec.kind() + "'");
        }
        Path dir = sessionDir(sessionId);
        String codeFile = spec.execId() + "." + kind.extension();
        String stdinFile = spec.execId() + ".stdin";
        try {
            HostFiles.writeReadableFile(dir.resolve(codeFile), spec.code());
            HostFiles.writeReadableFile(dir.resolve(stdinFile), spec.stdin() == null ? "" : spec.stdin());
            return runExec(sessionId, session.containerId(), command(kind, codeFile, stdinFile, spec.timeoutSec()), spec, listener);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxException("Interrupted while running an exec in session " + sessionId, e);
        } catch (NotFoundException | ConflictException e) {
            // The container is gone (NotFound) or stopped and on its way out (Conflict).
            throw new SessionGoneException("The container of session " + sessionId + " is not running any more", e);
        } catch (IOException | RuntimeException e) {
            throw new SandboxException("Could not run an exec in session " + sessionId + ": " + e.getMessage(), e);
        } finally {
            HostFiles.deleteFile(dir.resolve(codeFile));
            HostFiles.deleteFile(dir.resolve(stdinFile));
        }
    }

    /**
     * timeout -s KILL &lt;sec&gt; sh -c 'exec "$@" &lt; /exec/&lt;id&gt;.stdin' sh &lt;command...&gt; /exec/&lt;id&gt;.&lt;ext&gt;
     *
     * <p>The shell only sets up stdin and then replaces itself with the command, which gets the
     * code file as its last argument. The file names are made from the exec id, a UUID, so they
     * are safe to put in the shell text. timeout kills the command and everything it started.
     */
    private static String[] command(ExecKind kind, String codeFile, String stdinFile, int timeoutSec) {
        List<String> command = new ArrayList<>(List.of(
                "timeout", "-s", "KILL", Integer.toString(timeoutSec),
                "sh", "-c", "exec \"$@\" < " + EXEC_DIR + "/" + stdinFile, "sh"));
        command.addAll(kind.command());
        command.add(EXEC_DIR + "/" + codeFile);
        return command.toArray(String[]::new);
    }

    private SandboxResult runExec(
            UUID sessionId, String containerId, String[] command, ExecSpec spec, OutputListener listener)
            throws InterruptedException, SandboxException {
        String execId = docker.execCreateCmd(containerId)
                .withCmd(command)
                .withUser(ContainerRestrictions.UNPRIVILEGED_USER)
                .withWorkingDir(WORKSPACE)
                .withAttachStdout(true)
                .withAttachStderr(true)
                .exec()
                .getId();
        long startedAt = System.nanoTime();
        long giveUpAt = startedAt + TimeUnit.SECONDS.toNanos(spec.timeoutSec() + STOP_GRACE_SECONDS);
        try (OutputCollector output = new OutputCollector(properties.outputLimitBytes(), listener)) {
            docker.execStartCmd(execId).withDetach(false).exec(output);

            // The exec is over when its process has exited. The output stream is not a reliable
            // sign: a process the exec left running in the background can keep it open. Docker
            // reports an exec that has not started yet as not running too, but without an exit
            // code, so the exit code is what tells that it has finished.
            boolean outputEnded = false;
            InspectExecResponse state;
            while (true) {
                if (outputEnded) {
                    Thread.sleep(POLL_MILLIS);
                } else {
                    outputEnded = output.awaitEnd(POLL_MILLIS, TimeUnit.MILLISECONDS);
                }
                state = docker.inspectExecCmd(execId).exec();
                if (!Boolean.TRUE.equals(state.isRunning()) && state.getExitCodeLong() != null) {
                    break;
                }
                if (System.nanoTime() > giveUpAt) {
                    // The timeout inside the container did not stop it. The only sure way left
                    // is to end the whole session.
                    destroy(sessionId);
                    throw new SessionGoneException(
                            "An exec in session " + sessionId + " could not be stopped, so the session was ended", null);
                }
            }
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
            if (!outputEnded) {
                output.awaitEnd(OUTPUT_DRAIN_MILLIS, TimeUnit.MILLISECONDS);
            }

            int exitCode = state.getExitCodeLong().intValue();
            Outcome outcome;
            if (exitCode == EXIT_CODE_SIGKILL && durationMs >= spec.timeoutSec() * 1000L) {
                outcome = Outcome.TIMED_OUT;
            } else if (exitCode == EXIT_CODE_SIGKILL) {
                // Killed before its time limit. Nothing but the kernel's out-of-memory killer
                // sends SIGKILL in the container, short of the code killing itself.
                outcome = Outcome.OOM_KILLED;
            } else {
                outcome = Outcome.EXITED;
            }
            return new SandboxResult(outcome, exitCode, output.stdout(), output.stderr(), output.truncated(), durationMs);
        } catch (IOException e) {
            throw new SandboxException("Could not close the output of an exec in session " + sessionId, e);
        }
    }

    @Override
    public boolean isRunning(UUID sessionId) {
        Running session = sessions.get(sessionId);
        if (session == null) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(
                    docker.inspectContainerCmd(session.containerId()).exec().getState().getRunning());
        } catch (NotFoundException e) {
            return false;
        }
    }

    @Override
    public void destroy(UUID sessionId) {
        Running session = sessions.remove(sessionId);
        // An interrupted thread cannot talk to Docker, and the cleanup has to happen anyway.
        boolean interrupted = Thread.interrupted();
        try {
            if (session != null) {
                removeContainer(session.containerId());
            }
            try {
                for (Container container : containers(Map.of(SESSION_ID_LABEL, sessionId.toString()))) {
                    removeContainer(container.getId());
                }
            } catch (RuntimeException e) {
                log.warn("Could not look for containers of session {}", sessionId, e);
            }
            HostFiles.deleteTree(sessionDir(sessionId));
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public Set<UUID> removeLeftovers(String workerId) {
        Set<UUID> removed = new HashSet<>();
        for (Container container : containers(Map.of(WORKER_ID_LABEL, workerId))) {
            String label = container.getLabels() == null ? null : container.getLabels().get(SESSION_ID_LABEL);
            removeContainer(container.getId());
            if (label == null) {
                continue;
            }
            try {
                UUID sessionId = UUID.fromString(label);
                sessions.remove(sessionId);
                HostFiles.deleteTree(sessionDir(sessionId));
                removed.add(sessionId);
            } catch (IllegalArgumentException e) {
                log.warn("Removed container {} with a session label that is not an id: {}", container.getId(), label);
            }
        }
        return removed;
    }

    private List<Container> containers(Map<String, String> labels) {
        return docker.listContainersCmd().withShowAll(true).withLabelFilter(labels).exec();
    }

    private Path sessionDir(UUID sessionId) {
        return properties.jobsDir().resolve("sessions").resolve(sessionId.toString());
    }

    /** Removes what a start that failed half way left behind. */
    private void discard(String containerId, Path dir) {
        if (containerId != null) {
            removeContainer(containerId);
        }
        HostFiles.deleteTree(dir);
    }

    private void removeContainer(String containerId) {
        try {
            docker.removeContainerCmd(containerId).withForce(true).withRemoveVolumes(true).exec();
        } catch (NotFoundException e) {
            // Already gone.
        } catch (ConflictException e) {
            // Docker is already removing it, because it stopped and is set to remove itself.
        } catch (RuntimeException e) {
            log.warn("Could not remove container {}", containerId, e);
        }
    }
}
