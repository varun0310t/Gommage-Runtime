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
import io.gommage.common.session.InvalidWorkspacePathException;
import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import io.gommage.common.session.WorkspacePaths;
import io.gommage.sandbox.SandboxProperties.Environment;
import io.gommage.sandbox.SandboxProperties.ExecKind;
import io.gommage.sandbox.SandboxResult.Outcome;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Each exec is a {@code docker exec} into a container that stays up. /workspace is a tmpfs where
 * files carry over. /exec is the session's host folder, read-only, where each exec's code is
 * written, as for jobs.
 *
 * <p>The container's main process is {@code sleep}, so it stops and removes itself at the end of
 * its lifetime, even when its worker is gone.
 *
 * <p>A session with network access gets a sealed network of its own instead of none, shared only
 * with its own proxy, its one way out. The proxy is started first, and when the session ends both
 * containers are removed before the network.
 *
 * <p>Files are listed, read and written with {@code docker exec} too, as the container's user.
 * {@code docker cp} cannot be used: it does not see a tmpfs. Working inside the container also
 * means a path, or a link planted in /workspace, can only ever reach the container's own files.
 */
public final class DockerSessionSandbox implements SessionSandbox {

    public static final String SESSION_ID_LABEL = "gommage.session-id";

    private static final String WORKSPACE = WorkspacePaths.WORKSPACE;
    private static final String EXEC_DIR = "/exec";

    /** Generous, since /workspace is in memory. For a file that never ends, such as a named pipe. */
    private static final int LIST_TIMEOUT_SEC = 30;
    private static final int INFO_TIMEOUT_SEC = 10;
    private static final int COPY_TIMEOUT_SEC = 120;

    /**
     * $1 is the target, $2 a name next to it, $3 the upload in /exec. Copying to $2 and renaming it
     * over $1 means $1 is always the old file or the whole new one, never half of it.
     */
    private static final String WRITE_SCRIPT = """
            mkdir -p -- "$(dirname -- "$1")" || exit 1
            cp -T -- "$3" "$2" && mv -fT -- "$2" "$1" && exit 0
            rm -f -- "$2"
            exit 1
            """;

    /** What a process killed by SIGKILL exits with: 128 plus the signal number, 9. */
    private static final int EXIT_CODE_SIGKILL = 137;

    private static final long POLL_MILLIS = 50;

    /** The timeout inside the container normally stops an exec right at its limit. */
    private static final int STOP_GRACE_SECONDS = 5;

    private static final long OUTPUT_DRAIN_MILLIS = 1000;

    private static final Logger log = LoggerFactory.getLogger(DockerSessionSandbox.class);

    private final DockerClient docker;
    private final SandboxProperties properties;
    private final SessionNetworks networks;
    private final SessionProxies proxies;

    private final Map<UUID, Running> sessions = new ConcurrentHashMap<>();

    /** @param proxyContainerId null for a session without network access */
    private record Running(
            String containerId, String proxyContainerId, String environmentName, Environment environment, Path dir) {
    }

    public DockerSessionSandbox(
            DockerClient docker, SandboxProperties properties, SessionNetworks networks, SessionProxies proxies) {
        this.docker = docker;
        this.properties = properties;
        this.networks = networks;
        this.proxies = proxies;
    }

    @Override
    public String start(SessionSpec spec) throws SandboxException {
        Environment environment = properties.sessions().environments().get(spec.environment());
        if (environment == null) {
            throw new SandboxException("No session environment named '" + spec.environment() + "' is configured");
        }
        boolean networked = spec.network() != NetworkLevel.OFF;
        if (networked && !properties.egress().enabled()) {
            throw new SandboxException("Session " + spec.sessionId() + " needs " + spec.network()
                    + " network access, and gommage.sandbox.egress.enabled is off");
        }
        Path dir = workerDir(spec.workerId()).resolve(spec.sessionId().toString());
        String containerId = null;
        try {
            HostFiles.createReadableDir(dir);
            String networkMode = ContainerRestrictions.NO_NETWORK;
            String proxyContainerId = null;
            List<String> env = List.of();
            if (networked) {
                SessionNetworks.SessionNetwork network = networks.create(spec.sessionId(), spec.workerId());
                proxyContainerId = proxies.start(
                        spec.sessionId(),
                        spec.workerId(),
                        spec.network(),
                        spec.allowedHosts(),
                        network,
                        spec.lifetimeSec());
                networkMode = network.name();
                env = proxies.sandboxEnv(network);
            }
            // The files in /workspace are held in memory, so they get room of their own on top.
            int memoryMb = spec.memoryMb() + spec.workspaceMb();
            HostConfig hostConfig = ContainerRestrictions.hostConfig(
                            properties, spec.cpuMillicores(), memoryMb, spec.processes(), networkMode)
                    .withTmpFs(Map.of(
                            "/tmp", "rw,size=" + properties.tmpfsMb() + "m",
                            // Owned by the container's user, the only one who may write there.
                            WORKSPACE, "rw,size=" + spec.workspaceMb() + "m,uid=65534,gid=65534,mode=0755"))
                    .withBinds(new Bind(dir.toString(), new Volume(EXEC_DIR), AccessMode.ro))
                    // Without an init process, background processes that end would stay behind as
                    // zombies and use up the process limit.
                    .withInit(true)
                    .withAutoRemove(true);
            containerId = docker.createContainerCmd(environment.image())
                    .withCmd("sleep", Integer.toString(spec.lifetimeSec()))
                    .withUser(ContainerRestrictions.UNPRIVILEGED_USER)
                    .withWorkingDir(WORKSPACE)
                    .withEnv(env)
                    .withLabels(Map.of(
                            SESSION_ID_LABEL, spec.sessionId().toString(),
                            WorkerIds.LABEL, spec.workerId()))
                    .withHostConfig(hostConfig)
                    .exec()
                    .getId();
            docker.startContainerCmd(containerId).exec();
            sessions.put(
                    spec.sessionId(), new Running(containerId, proxyContainerId, spec.environment(), environment, dir));
            return containerId;
        } catch (NotFoundException e) {
            discard(spec.sessionId(), containerId, dir);
            throw new SandboxException(
                    "Docker could not find what session " + spec.sessionId() + " needs. Is the image '"
                            + environment.image() + "' built? " + e.getMessage(),
                    e);
        } catch (SandboxException e) {
            discard(spec.sessionId(), containerId, dir);
            throw e;
        } catch (IOException | RuntimeException e) {
            discard(spec.sessionId(), containerId, dir);
            throw new SandboxException("Could not start session " + spec.sessionId() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public SandboxResult exec(UUID sessionId, ExecSpec spec, OutputListener listener) throws SandboxException {
        Running session = running(sessionId);
        ExecKind kind = session.environment().execKinds().get(spec.kind());
        if (kind == null) {
            throw new SandboxException(
                    "Environment '" + session.environmentName() + "' has no exec kind '" + spec.kind() + "'");
        }
        Path dir = session.dir();
        String codeFile = spec.execId() + "." + kind.extension();
        String stdinFile = spec.execId() + ".stdin";
        try {
            HostFiles.writeReadableFile(dir.resolve(codeFile), spec.code());
            HostFiles.writeReadableFile(dir.resolve(stdinFile), spec.stdin() == null ? "" : spec.stdin());
            return runExec(
                    sessionId,
                    session.containerId(),
                    command(kind, codeFile, stdinFile, spec.timeoutSec()),
                    spec.timeoutSec(),
                    listener);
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
     * The shell only sets up stdin, then replaces itself with the command. The file names come from
     * the exec id, a UUID, so they are safe to put in the shell text.
     */
    private static String[] command(ExecKind kind, String codeFile, String stdinFile, int timeoutSec) {
        List<String> command = new ArrayList<>(List.of(
                "timeout", "-s", "KILL", Integer.toString(timeoutSec),
                "sh", "-c", "exec \"$@\" < " + EXEC_DIR + "/" + stdinFile, "sh"));
        command.addAll(kind.command());
        command.add(EXEC_DIR + "/" + codeFile);
        return command.toArray(String[]::new);
    }

    /** The command must stop itself at timeoutSec. If it is still running a little after, the session is ended. */
    private SandboxResult runExec(
            UUID sessionId, String containerId, String[] command, int timeoutSec, OutputListener listener)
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
        long giveUpAt = startedAt + TimeUnit.SECONDS.toNanos(timeoutSec + STOP_GRACE_SECONDS);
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
            if (exitCode == EXIT_CODE_SIGKILL && durationMs >= timeoutSec * 1000L) {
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

    // ---- files in /workspace ----------------------------------------------------------------

    @Override
    public WorkspaceListing listFiles(UUID sessionId) throws SandboxException {
        // For each entry: its type, size, last change in seconds and path below /workspace. Each
        // entry ends with NUL, the one character a path cannot hold, and the path comes last, so
        // a name with a tab or a newline in it is still read whole. head stops find early in a
        // workspace with very many files: one entry more than a listing holds shows there were more.
        SandboxResult result = runCommand(sessionId, LIST_TIMEOUT_SEC, "sh", "-c",
                "find " + WORKSPACE + " -mindepth 1 -printf '%y\\t%s\\t%T@\\t%P\\0' | head -z -n "
                        + (WorkspaceListing.MAX_ENTRIES + 1));
        if (result.exitCode() != 0) {
            throw new SandboxException("Could not list the files of session " + sessionId + ": " + reason(result.stderr()));
        }
        // Only whole entries: the output limit can cut the last one off.
        String output = result.stdout();
        int end = output.lastIndexOf('\0');
        List<WorkspaceFile> files = new ArrayList<>();
        if (end >= 0) {
            for (String entry : output.substring(0, end).split("\0")) {
                String[] fields = entry.split("\t", 4);
                files.add(new WorkspaceFile(fields[3], type(fields[0]), Long.parseLong(fields[1]), instant(fields[2])));
            }
        }
        boolean truncated = files.size() > WorkspaceListing.MAX_ENTRIES || result.outputTruncated();
        files.sort(Comparator.comparing(WorkspaceFile::path));
        return new WorkspaceListing(files.subList(0, Math.min(files.size(), WorkspaceListing.MAX_ENTRIES)), truncated);
    }

    @Override
    public WorkspaceFile fileInfo(UUID sessionId, String path) throws SandboxException {
        String relative = WorkspacePaths.normalize(path);
        // -L follows a link to what it points to, which is what reading the path reads.
        SandboxResult result = runCommand(
                sessionId, INFO_TIMEOUT_SEC, "stat", "-L", "-c", "%F\t%s\t%Y", "--", WORKSPACE + "/" + relative);
        if (result.exitCode() != 0) {
            throw new WorkspaceFileNotFoundException(relative, "There is no file " + relative + " in " + WORKSPACE);
        }
        String[] fields = result.stdout().strip().split("\t");
        // "regular file", or "regular empty file" for one of no bytes.
        if (!fields[0].startsWith("regular")) {
            throw new WorkspaceFileNotFoundException(relative, relative + " is " + describe(fields[0]) + ", not a file");
        }
        return new WorkspaceFile(
                relative, WorkspaceFile.Type.FILE, Long.parseLong(fields[1]), Instant.ofEpochSecond(Long.parseLong(fields[2])));
    }

    @Override
    public long readFile(UUID sessionId, String path, OutputStream target) throws SandboxException {
        String relative = WorkspacePaths.normalize(path);
        Running session = running(sessionId);
        try (ByteCopier copier = new ByteCopier(target)) {
            String execId = docker.execCreateCmd(session.containerId())
                    .withCmd(withTimeout(COPY_TIMEOUT_SEC, "cat", "--", WORKSPACE + "/" + relative))
                    .withUser(ContainerRestrictions.UNPRIVILEGED_USER)
                    .withWorkingDir(WORKSPACE)
                    .withAttachStdout(true)
                    .withAttachStderr(true)
                    .exec()
                    .getId();
            docker.execStartCmd(execId).withDetach(false).exec(copier);
            // cat has no background processes to hold the output open, so it ends with cat.
            if (!copier.awaitEnd(COPY_TIMEOUT_SEC + STOP_GRACE_SECONDS, TimeUnit.SECONDS)) {
                throw new SandboxException("Reading " + relative + " in session " + sessionId + " did not end");
            }
            int exitCode = exitCodeOf(execId);
            if (copier.writeFailure() != null) {
                throw new SandboxException(
                        "Could not pass on " + relative + " of session " + sessionId + ": " + copier.writeFailure().getMessage(),
                        copier.writeFailure());
            }
            if (exitCode == EXIT_CODE_SIGKILL) {
                throw new SandboxException(
                        "Reading " + relative + " in session " + sessionId + " took longer than " + COPY_TIMEOUT_SEC + " seconds");
            }
            if (exitCode != 0) {
                throw notReadable(relative, copier.stderr());
            }
            return copier.copied();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxException("Interrupted while reading " + relative + " in session " + sessionId, e);
        } catch (NotFoundException | ConflictException e) {
            throw new SessionGoneException("The container of session " + sessionId + " is not running any more", e);
        } catch (IOException | RuntimeException e) {
            throw new SandboxException("Could not read " + relative + " in session " + sessionId + ": " + e.getMessage(), e);
        }
    }

    /**
     * The upload is first written to the session's folder on the host, which the container sees
     * read-only at /exec, the same way an exec's code reaches it. Then it is copied into
     * /workspace inside the container. So the container never gets a writable host folder, and no
     * input has to be fed into a docker exec.
     */
    @Override
    public long writeFile(UUID sessionId, String path, InputStream content, long maxBytes) throws SandboxException {
        String relative = WorkspacePaths.normalize(path);
        Running session = running(sessionId);
        String uploadId = UUID.randomUUID().toString();
        Path hostCopy = session.dir().resolve(uploadId + ".upload");
        try {
            long size = HostFiles.writeReadableFile(hostCopy, content, maxBytes);
            String target = WORKSPACE + "/" + relative;
            // In the same folder, so the rename replaces the file in one step. Not made from the
            // file's own name, which may already be as long as a name can be.
            String partial = target.substring(0, target.lastIndexOf('/') + 1) + "." + uploadId + ".part";
            SandboxResult result = runCommand(
                    sessionId, COPY_TIMEOUT_SEC, "sh", "-c", WRITE_SCRIPT, "sh", target, partial, EXEC_DIR + "/" + hostCopy.getFileName());
            if (result.exitCode() == EXIT_CODE_SIGKILL) {
                throw new SandboxException(
                        "Writing " + relative + " in session " + sessionId + " took longer than " + COPY_TIMEOUT_SEC + " seconds");
            }
            if (result.exitCode() != 0 && result.stderr().contains("No space left on device")) {
                throw new FileTooLargeException("The file does not fit in the space left in " + WORKSPACE);
            }
            if (result.exitCode() != 0) {
                // Such as a folder already at that path, or a file where a folder of it should be.
                throw new InvalidWorkspacePathException(relative + " cannot be written: " + reason(result.stderr()));
            }
            return size;
        } catch (IOException e) {
            throw new SandboxException("Could not take the upload for session " + sessionId + ": " + e.getMessage(), e);
        } finally {
            HostFiles.deleteFile(hostCopy);
        }
    }

    private Running running(UUID sessionId) throws SandboxException {
        Running session = sessions.get(sessionId);
        if (session == null) {
            throw new SandboxException("Session " + sessionId + " is not running here");
        }
        return session;
    }

    private SandboxResult runCommand(UUID sessionId, int timeoutSec, String... command) throws SandboxException {
        Running session = running(sessionId);
        try {
            return runExec(sessionId, session.containerId(), withTimeout(timeoutSec, command), timeoutSec, OutputListener.NONE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxException("Interrupted while working on the files of session " + sessionId, e);
        } catch (NotFoundException | ConflictException e) {
            throw new SessionGoneException("The container of session " + sessionId + " is not running any more", e);
        } catch (RuntimeException e) {
            throw new SandboxException("Could not work on the files of session " + sessionId + ": " + e.getMessage(), e);
        }
    }

    private static String[] withTimeout(int timeoutSec, String... command) {
        List<String> all = new ArrayList<>(List.of("timeout", "-s", "KILL", Integer.toString(timeoutSec)));
        all.addAll(List.of(command));
        return all.toArray(String[]::new);
    }

    /** After the output has ended, it can take Docker a moment to report the exit code. */
    private int exitCodeOf(String execId) throws InterruptedException, SandboxException {
        long giveUpAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(STOP_GRACE_SECONDS);
        while (true) {
            InspectExecResponse state = docker.inspectExecCmd(execId).exec();
            if (!Boolean.TRUE.equals(state.isRunning()) && state.getExitCodeLong() != null) {
                return state.getExitCodeLong().intValue();
            }
            if (System.nanoTime() > giveUpAt) {
                throw new SandboxException("Exec " + execId + " did not end after its output did");
            }
            Thread.sleep(POLL_MILLIS);
        }
    }

    private static SandboxException notReadable(String relative, String stderr) {
        if (stderr.contains("No such file or directory")) {
            return new WorkspaceFileNotFoundException(relative, "There is no file " + relative + " in " + WORKSPACE);
        }
        if (stderr.contains("Is a directory")) {
            return new WorkspaceFileNotFoundException(relative, relative + " is a folder, not a file");
        }
        return new WorkspaceFileNotFoundException(relative, relative + " cannot be read: " + reason(stderr));
    }

    /** Such as "cannot create directory '/workspace/a': File exists". Safe to show: only container paths. */
    private static String reason(String stderr) {
        String line = stderr.strip().lines().findFirst().orElse("unknown error");
        int colon = line.indexOf(": ");
        return colon >= 0 ? line.substring(colon + 2) : line;
    }

    private static WorkspaceFile.Type type(String letter) {
        return switch (letter) {
            case "f" -> WorkspaceFile.Type.FILE;
            case "d" -> WorkspaceFile.Type.FOLDER;
            case "l" -> WorkspaceFile.Type.LINK;
            default -> WorkspaceFile.Type.OTHER;
        };
    }

    /** Such as 1764500000.1234567890. */
    private static Instant instant(String secondsWithFraction) {
        int dot = secondsWithFraction.indexOf('.');
        if (dot < 0) {
            return Instant.ofEpochSecond(Long.parseLong(secondsWithFraction));
        }
        String fraction = (secondsWithFraction.substring(dot + 1) + "000000000").substring(0, 9);
        return Instant.ofEpochSecond(Long.parseLong(secondsWithFraction.substring(0, dot)), Long.parseLong(fraction));
    }

    private static String describe(String statType) {
        return switch (statType) {
            case "directory" -> "a folder";
            case "fifo" -> "a named pipe";
            default -> "a " + statType;
        };
    }

    @Override
    public boolean isRunning(UUID sessionId) {
        Running session = sessions.get(sessionId);
        if (session == null) {
            return false;
        }
        // Without its proxy, a networked session has lost its way out: the caller ends it.
        return isRunning(session.containerId())
                && (session.proxyContainerId() == null || isRunning(session.proxyContainerId()));
    }

    private boolean isRunning(String containerId) {
        try {
            return Boolean.TRUE.equals(docker.inspectContainerCmd(containerId).exec().getState().getRunning());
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
            logProxyTrails(Map.of(SESSION_ID_LABEL, sessionId.toString()));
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
            networks.remove(sessionId);
            deleteFolderOf(sessionId);
            proxies.removeFolder(sessionId);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public Set<UUID> removeLeftovers(String workerId) {
        Path workerDir = workerDir(workerId);
        Set<UUID> removed = new HashSet<>();
        logProxyTrails(Map.of(WorkerIds.LABEL, workerId));
        // Both labels: the worker's job containers carry its id too, and they are not this
        // sandbox's to remove.
        List<Container> containers = docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(List.of(WorkerIds.LABEL + "=" + workerId, SESSION_ID_LABEL))
                .exec();
        for (Container container : containers) {
            String label = container.getLabels() == null ? null : container.getLabels().get(SESSION_ID_LABEL);
            removeContainer(container.getId());
            if (label == null) {
                continue;
            }
            try {
                UUID sessionId = UUID.fromString(label);
                sessions.remove(sessionId);
                removed.add(sessionId);
            } catch (IllegalArgumentException e) {
                log.warn("Removed container {} with a session label that is not an id: {}", container.getId(), label);
            }
        }
        // All of them at once, so also the networks and folders of sessions whose containers are
        // gone already, such as one that removed itself at the end of its lifetime while this
        // worker was down.
        networks.removeLeftovers(workerId);
        HostFiles.deleteTree(workerDir);
        proxies.removeLeftoverFolders(workerId);
        return removed;
    }

    private List<Container> containers(Map<String, String> labels) {
        return docker.listContainersCmd().withShowAll(true).withLabelFilter(labels).exec();
    }

    private Path workerDir(String workerId) {
        return properties.jobsDir().resolve("sessions").resolve(WorkerIds.checked(workerId));
    }

    /** Session ids are unique, so the folder can be found without knowing the worker. */
    private void deleteFolderOf(UUID sessionId) {
        Path sessionsDir = properties.jobsDir().resolve("sessions");
        if (!Files.isDirectory(sessionsDir)) {
            return;
        }
        try (Stream<Path> workerDirs = Files.list(sessionsDir)) {
            workerDirs.forEach(workerDir -> HostFiles.deleteTree(workerDir.resolve(sessionId.toString())));
        } catch (IOException | UncheckedIOException e) {
            log.warn("Could not look for the folder of session {}", sessionId, e);
        }
    }

    /** Before the proxies go, so where their sessions went is kept in this worker's log. */
    private void logProxyTrails(Map<String, String> labels) {
        Map<String, String> proxyLabels = new HashMap<>(labels);
        proxyLabels.put(SessionProxies.ROLE_LABEL, SessionProxies.PROXY_ROLE);
        try {
            for (Container proxy : containers(proxyLabels)) {
                String sessionId = proxy.getLabels() == null ? null : proxy.getLabels().get(SESSION_ID_LABEL);
                if (sessionId != null) {
                    proxies.logTrail(UUID.fromString(sessionId), proxy.getId());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Could not look for the proxies labelled {}", labels, e);
        }
    }

    private void discard(UUID sessionId, String containerId, Path dir) {
        if (containerId != null) {
            removeContainer(containerId);
        }
        // Such as a proxy that started.
        try {
            for (Container container : containers(Map.of(SESSION_ID_LABEL, sessionId.toString()))) {
                removeContainer(container.getId());
            }
        } catch (RuntimeException e) {
            log.warn("Could not look for containers of session {}", sessionId, e);
        }
        networks.remove(sessionId);
        proxies.removeFolder(sessionId);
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
