package io.gommage.worker.session;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.common.session.AllowedHosts;
import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.common.session.StartSessionResponse;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import io.gommage.common.session.WorkspacePaths;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import io.gommage.sandbox.ExecSpec;
import io.gommage.sandbox.FileTooLargeException;
import io.gommage.sandbox.SandboxException;
import io.gommage.sandbox.SandboxProperties;
import io.gommage.sandbox.SandboxProperties.Environment;
import io.gommage.sandbox.SandboxResult;
import io.gommage.sandbox.SessionGoneException;
import io.gommage.sandbox.SessionSandbox;
import io.gommage.sandbox.SessionSpec;
import io.gommage.sandbox.WorkspaceFileNotFoundException;
import io.gommage.worker.ResultStatus;
import io.gommage.worker.WorkerProperties;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The API owns the session's row. This worker only writes when the session was last used, and the
 * reason when it ends a session itself: IDLE_TIMEOUT, MAX_LIFETIME, CRASHED or WORKER_LOST.
 *
 * <p>Execs to one session take turns, in the order they came. File requests do not wait in that
 * line, so a file can be read while an exec runs.
 */
@Component
public class Sessions {

    /** The check here ends a session on time. The container's own limit is a backstop for when this worker is gone. */
    static final int CONTAINER_EXTRA_LIFETIME_SEC = 60;

    private static final Logger log = LoggerFactory.getLogger(Sessions.class);

    private final SessionSandbox sandbox;
    private final SessionRepository sessionRows;
    private final Map<String, Environment> environments;
    private final SandboxProperties.Egress egress;
    private final String workerId;
    private final int maxSessions;
    private final int sessionMemoryMb;
    private final int maxWaitingExecs;

    private final Map<UUID, Held> held = new ConcurrentHashMap<>();

    /** Guarded by "this". */
    private final Map<UUID, StartSessionRequest> starting = new HashMap<>();

    /** Guarded by "this". */
    private boolean shuttingDown;

    /** So two checks never overlap. */
    private final AtomicBoolean checking = new AtomicBoolean();

    public Sessions(
            SessionSandbox sandbox,
            SessionRepository sessionRows,
            SandboxProperties sandboxProperties,
            WorkerProperties workerProperties) {
        this.sandbox = sandbox;
        this.sessionRows = sessionRows;
        this.environments = sandboxProperties.sessions().environments();
        this.egress = sandboxProperties.egress();
        this.workerId = workerProperties.id();
        this.maxSessions = workerProperties.maxSessions();
        this.sessionMemoryMb = workerProperties.sessionMemoryMb();
        this.maxWaitingExecs = workerProperties.maxWaitingExecs();
    }

    // ---- starting ---------------------------------------------------------------------------

    public StartSessionResponse start(StartSessionRequest request) {
        validate(request);
        checkNetwork(request);
        UUID id = request.sessionId();
        takePlace(request);

        Held session = new Held(request, Instant.now());
        String containerId;
        try {
            containerId = sandbox.start(new SessionSpec(
                    id,
                    workerId,
                    request.environment(),
                    request.network(),
                    request.allowedHosts(),
                    request.cpuMillicores(),
                    request.memoryMb(),
                    request.workspaceMb(),
                    request.processes(),
                    request.maxLifetimeSec() + CONTAINER_EXTRA_LIFETIME_SEC));
        } catch (SandboxException | RuntimeException e) {
            synchronized (this) {
                starting.remove(id);
            }
            throw new StartFailedException(id, e);
        }

        boolean kept;
        synchronized (this) {
            starting.remove(id);
            kept = !shuttingDown;
            if (kept) {
                session.used(Instant.now());
                held.put(id, session);
            }
        }
        if (!kept) {
            // Shutdown has already ended every session it found, and this one was not there yet.
            sandbox.destroy(id);
            throw new NoRoomException("Worker " + workerId + " is shutting down");
        }
        log.info("Session {} started in container {}", id, containerId);
        return new StartSessionResponse(containerId);
    }

    private void validate(StartSessionRequest request) {
        if (request.sessionId() == null) {
            throw new InvalidSessionRequestException("sessionId is required");
        }
        if (request.environment() == null || !environments.containsKey(request.environment())) {
            throw new InvalidSessionRequestException("There is no environment '" + request.environment()
                    + "'. This worker has: " + String.join(", ", sorted(environments.keySet())));
        }
        if (request.cpuMillicores() < 1
                || request.memoryMb() < 1
                || request.workspaceMb() < 1
                || request.processes() < 1
                || request.idleTimeoutSec() < 1
                || request.maxLifetimeSec() < 1) {
            throw new InvalidSessionRequestException("cpuMillicores, memoryMb, workspaceMb, processes, "
                    + "idleTimeoutSec and maxLifetimeSec must all be at least 1");
        }
        try {
            AllowedHosts.checked(request.network(), request.allowedHosts());
        } catch (IllegalArgumentException e) {
            throw new InvalidSessionRequestException(e.getMessage());
        }
    }

    /**
     * The API places a networked session only on a worker that registered as giving its level. PUBLIC
     * needs its own switch, as anything the sandbox can read could then leave.
     */
    private void checkNetwork(StartSessionRequest request) {
        NetworkLevel network = request.network();
        boolean given = switch (network) {
            case OFF -> true;
            case ALLOWLIST -> egress.enabled();
            case PUBLIC -> egress.enabled() && egress.allowPublic();
        };
        if (!given) {
            throw new NetworkUnavailableException(
                    "Worker " + workerId + " cannot give sessions " + network + " network access");
        }
    }

    /**
     * Counts the session against this worker's room while its container starts. The API checks the
     * same before it picks a worker, but two API instances can pick this one at once.
     */
    private synchronized void takePlace(StartSessionRequest request) {
        UUID id = request.sessionId();
        if (held.containsKey(id) || starting.containsKey(id)) {
            throw new AlreadyStartedException(id);
        }
        if (shuttingDown) {
            throw new NoRoomException("Worker " + workerId + " is shutting down");
        }
        if (held.size() + starting.size() >= maxSessions) {
            throw new NoRoomException(
                    "Worker " + workerId + " already holds " + maxSessions + " session(s), as many as it may");
        }
        Stream<StartSessionRequest> live = Stream.concat(
                held.values().stream().map(session -> session.request), starting.values().stream());
        long usedMb = live.mapToLong(Sessions::memoryOf).sum();
        if (usedMb + memoryOf(request) > sessionMemoryMb) {
            throw new NoRoomException("Worker " + workerId + " has " + (sessionMemoryMb - usedMb) + " MB of its "
                    + sessionMemoryMb + " MB for sessions left, and this session needs " + memoryOf(request) + " MB");
        }
        starting.put(id, request);
    }

    /** /workspace is held in memory too. */
    private static int memoryOf(StartSessionRequest request) {
        return request.memoryMb() + request.workspaceMb();
    }

    // ---- execs ------------------------------------------------------------------------------

    public ExecResult exec(UUID id, ExecRequest request) {
        Held session = held.get(id);
        if (session == null) {
            throw notHeldHere(id);
        }
        validate(session, request);
        if (session.execs.incrementAndGet() > maxWaitingExecs + 1) {
            session.execs.decrementAndGet();
            throw new SessionBusyException(id, maxWaitingExecs);
        }
        try {
            session.line.lock();
            try {
                return runInTurn(session, request);
            } finally {
                session.line.unlock();
            }
        } finally {
            // Before the count goes down, so the check never sees no exec and an old last use.
            session.used(Instant.now());
            session.execs.decrementAndGet();
        }
    }

    private ExecResult runInTurn(Held session, ExecRequest request) {
        UUID id = session.id();
        if (session.endReason() != null) {
            // It ended while this exec waited.
            throw new SessionEndedException(id, session.endReason());
        }
        SandboxResult result;
        try {
            result = sandbox.exec(
                    id,
                    new ExecSpec(UUID.randomUUID(), request.language(), request.code(), request.stdin(), request.timeoutSec()));
        } catch (SandboxException e) {
            if (e instanceof SessionGoneException && session.markEnded(SessionEndReason.CRASHED)) {
                log.debug("Session {} crashed during an exec", id, e);
                end(session, SessionEndReason.CRASHED);
            }
            if (session.endReason() != null) {
                // Ended by this exec as CRASHED, or by something else first, such as the check at
                // the maximum lifetime. Either way the container went away under the exec.
                throw new SessionEndedException(id, session.endReason());
            }
            // The cause can name host paths and Docker internals, so it goes to the log only.
            log.error("An exec in session {} could not be run", id, e);
            return new ExecResult(JobStatus.FAILED, FailureReason.SANDBOX_ERROR, null, "", "", false, 0);
        }
        if (session.endReason() != null) {
            // It ended while this exec ran, such as by a delete. Removing the container killed the
            // exec, and a killed exec on its own reads as OOM_KILLED.
            throw new SessionEndedException(id, session.endReason());
        }
        session.used(Instant.now());
        touchRow(id);
        ResultStatus status = ResultStatus.of(result);
        return new ExecResult(
                status.status(),
                status.failureReason(),
                result.exitCode(),
                result.stdout(),
                result.stderr(),
                result.outputTruncated(),
                result.durationMs());
    }

    private void validate(Held session, ExecRequest request) {
        Set<String> languages = environments.get(session.environment()).execKinds().keySet();
        if (request.language() == null || !languages.contains(request.language())) {
            throw new InvalidSessionRequestException("Session " + session.id() + " cannot run '" + request.language()
                    + "'. It can run: " + String.join(", ", sorted(languages)));
        }
        if (request.code() == null) {
            throw new InvalidSessionRequestException("code is required");
        }
        if (request.timeoutSec() < 1) {
            throw new InvalidSessionRequestException("timeoutSec must be at least 1");
        }
    }

    /** 409 with the reason for a session that has ended, 404 for one that has not. */
    private RuntimeException notHeldHere(UUID id) {
        Session row = sessionRows.findById(id).orElse(null);
        if (row != null && row.getStatus().isFinal()) {
            return new SessionEndedException(id, row.getEndReason());
        }
        return new NotHeldHereException(id);
    }

    private void touchRow(UUID id) {
        try {
            sessionRows.touch(id, Instant.now());
        } catch (RuntimeException e) {
            // Only the API's view of the session goes stale. The idle check here uses its own time.
            log.warn("Could not record the last use of session {}", id, e);
        }
    }

    // ---- files ------------------------------------------------------------------------------

    public WorkspaceListing listFiles(UUID id) {
        return onFiles(id, _ -> sandbox.listFiles(id));
    }

    public WorkspaceFile fileInfo(UUID id, String path) {
        return onFiles(id, _ -> sandbox.fileInfo(id, path));
    }

    /**
     * Exactly as many bytes as {@link #fileInfo} saw, because that length has already gone to the
     * client. A file that grew since is cut there.
     *
     * @throws IOException if the file got shorter since
     */
    public void readFile(UUID id, WorkspaceFile file, OutputStream target) throws IOException {
        long read = onFiles(id, _ -> sandbox.readFile(id, file.path(), new CappedOutputStream(target, file.size())));
        if (read < file.size()) {
            throw new IOException(file.path() + " got shorter while it was read");
        }
    }

    public WorkspaceFile writeFile(UUID id, String path, InputStream content) {
        long size = onFiles(id, session -> sandbox.writeFile(id, path, content, session.workspaceBytes()));
        return new WorkspaceFile(WorkspacePaths.normalize(path), WorkspaceFile.Type.FILE, size, Instant.now());
    }

    /** With the same 404 and 409 as an exec. */
    private <T> T onFiles(UUID id, FileWork<T> work) {
        Held session = held.get(id);
        if (session == null) {
            throw notHeldHere(id);
        }
        session.fileOps.incrementAndGet();
        try {
            if (session.endReason() != null) {
                throw new SessionEndedException(id, session.endReason());
            }
            T result = work.run(session);
            touchRow(id);
            return result;
        } catch (WorkspaceFileNotFoundException e) {
            throw new MissingFileException(e.path(), e.getMessage());
        } catch (FileTooLargeException e) {
            throw new UploadTooLargeException(e.getMessage());
        } catch (SandboxException e) {
            if (e instanceof SessionGoneException && session.markEnded(SessionEndReason.CRASHED)) {
                end(session, SessionEndReason.CRASHED);
            }
            if (session.endReason() != null) {
                throw new SessionEndedException(id, session.endReason());
            }
            throw new FilesFailedException(id, e);
        } finally {
            // Before the count goes down, so the check never sees no use and an old last use.
            session.used(Instant.now());
            session.fileOps.decrementAndGet();
        }
    }

    @FunctionalInterface
    private interface FileWork<T> {
        T run(Held session) throws SandboxException;
    }

    // ---- ending -----------------------------------------------------------------------------

    /**
     * A running exec is stopped and gets 409 CLOSED, like the waiting ones. Does not write the row:
     * the API has already ended it.
     */
    public void delete(UUID id) {
        Held session = held.get(id);
        if (session == null) {
            // Nothing held, but a container may be left from a start the API gave up waiting for.
            sandbox.destroy(id);
            return;
        }
        if (session.markEnded(SessionEndReason.CLOSED)) {
            sandbox.destroy(id);
            held.remove(id, session);
            log.info("Session {} was closed", id);
        }
        // Otherwise it is already being ended for another reason, which stays.
    }

    /**
     * At a fixed rate, so each check gets a thread of its own: on Spring's one scheduler thread, a
     * check stuck on a slow Docker would hold up the heartbeat too.
     */
    @Scheduled(fixedRateString = "${gommage.worker.session-check-every:30s}")
    void check() {
        if (held.isEmpty()) {
            return;
        }
        if (!checking.compareAndSet(false, true)) {
            log.warn("The last session check is still running, so this one is skipped");
            return;
        }
        try {
            dropThoseEndedByTheApi();
            Instant now = Instant.now();
            for (Held session : held.values()) {
                try {
                    SessionEndReason due = dueEnd(session, now);
                    if (due != null && session.markEnded(due)) {
                        end(session, due);
                    }
                } catch (RuntimeException e) {
                    log.warn("Could not check session {}. Trying again at the next check.", session.id(), e);
                }
            }
        } finally {
            checking.set(false);
        }
    }

    private SessionEndReason dueEnd(Held session, Instant now) {
        if (now.isAfter(session.expiresAt())) {
            return SessionEndReason.MAX_LIFETIME;
        }
        if (session.execs.get() == 0 && session.fileOps.get() == 0 && now.isAfter(session.idleUntil())) {
            return SessionEndReason.IDLE_TIMEOUT;
        }
        if (!sandbox.isRunning(session.id())) {
            return SessionEndReason.CRASHED;
        }
        return null;
    }

    /**
     * Such as one the API ended as CLOSED when its delete did not reach this worker, or as
     * WORKER_LOST after a late heartbeat. A missing row is left to the idle and lifetime checks.
     */
    private void dropThoseEndedByTheApi() {
        List<Session> rows;
        try {
            rows = sessionRows.findAllById(List.copyOf(held.keySet()));
        } catch (RuntimeException e) {
            log.warn("Could not read the rows of the sessions this worker holds. Trying again at the next check.", e);
            return;
        }
        for (Session row : rows) {
            if (!row.getStatus().isFinal()) {
                continue;
            }
            Held session = held.get(row.getId());
            if (session != null && session.markEnded(row.getEndReason())) {
                log.info("Session {} was ended elsewhere ({}), removing its container", row.getId(), row.getEndReason());
                sandbox.destroy(row.getId());
                held.remove(row.getId(), session);
            }
        }
    }

    /** Nobody could reach them afterwards. */
    @EventListener(ContextClosedEvent.class)
    void endAllOnShutdown() {
        synchronized (this) {
            shuttingDown = true;
        }
        for (Held session : held.values()) {
            if (session.markEnded(SessionEndReason.WORKER_LOST)) {
                end(session, SessionEndReason.WORKER_LOST);
            }
        }
    }

    /** For a session the caller has just marked as ended. */
    private void end(Held session, SessionEndReason reason) {
        sandbox.destroy(session.id());
        held.remove(session.id(), session);
        try {
            sessionRows.end(session.id(), reason, Instant.now());
        } catch (RuntimeException e) {
            log.error("Session {} ended ({}), but that could not be written to the database", session.id(), reason, e);
            return;
        }
        if (reason == SessionEndReason.CRASHED) {
            log.warn("Session {} ended: its container stopped while the session was active", session.id());
        } else {
            log.info("Session {} ended: {}", session.id(), reason);
        }
    }

    // ---- for tests --------------------------------------------------------------------------

    boolean holds(UUID id) {
        return held.containsKey(id);
    }

    int execsInLine(UUID id) {
        Held session = held.get(id);
        return session == null ? 0 : session.execs.get();
    }

    private static List<String> sorted(Set<String> names) {
        return names.stream().sorted().toList();
    }

    private static final class Held {

        private final StartSessionRequest request;
        private final Instant createdAt;
        private volatile Instant lastUsedAt;

        /** Fair, so execs run in the order they came. */
        final ReentrantLock line = new ReentrantLock(true);

        final AtomicInteger execs = new AtomicInteger();

        /** A long download keeps the session from going idle. */
        final AtomicInteger fileOps = new AtomicInteger();

        /** The first reason set stays. */
        private final AtomicReference<SessionEndReason> endReason = new AtomicReference<>();

        Held(StartSessionRequest request, Instant createdAt) {
            this.request = request;
            this.createdAt = createdAt;
            this.lastUsedAt = createdAt;
        }

        UUID id() {
            return request.sessionId();
        }

        String environment() {
            return request.environment();
        }

        Instant expiresAt() {
            return createdAt.plusSeconds(request.maxLifetimeSec());
        }

        /** A larger upload could never fit. */
        long workspaceBytes() {
            return request.workspaceMb() * 1024L * 1024L;
        }

        Instant idleUntil() {
            return lastUsedAt.plusSeconds(request.idleTimeoutSec());
        }

        void used(Instant now) {
            lastUsedAt = now;
        }

        SessionEndReason endReason() {
            return endReason.get();
        }

        /** @return true if this call ended it. Only that caller goes on to remove it. */
        boolean markEnded(SessionEndReason reason) {
            return endReason.compareAndSet(null, reason);
        }
    }
}
