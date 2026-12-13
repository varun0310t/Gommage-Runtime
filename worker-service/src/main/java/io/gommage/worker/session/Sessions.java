package io.gommage.worker.session;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The sessions this worker holds. Starts their containers, runs their execs one at a time, and
 * ends them.
 *
 * <p>The API owns the session's row: it inserts it as STARTING, marks it ACTIVE once this worker
 * has started the container, and ends it as CLOSED when the client deletes it. This worker writes
 * to the row in two cases only: the last time the session was used, and the reason when it ends a
 * session itself (IDLE_TIMEOUT, MAX_LIFETIME, CRASHED, WORKER_LOST).
 *
 * <p>Execs to one session wait in line and run one at a time, in the order they came. Execs to
 * different sessions run side by side. At most one exec runs and {@code max-waiting-execs} wait
 * per session; one more gets 429.
 *
 * <p>Listing, reading and writing the files in /workspace does not wait in that line, so a file
 * can be read while an exec runs. Each counts as use of the session.
 *
 * <p>Every {@code session-check-every} a check ends the sessions that are past their maximum
 * lifetime, idle for their idle timeout, or whose container has died. It also drops the sessions
 * the API has ended, removing their containers.
 */
@Component
public class Sessions {

    /**
     * How much longer than its maximum lifetime a session's container lives. The check here ends
     * the session on time; the container's own limit is a backstop for when this worker is gone.
     */
    static final int CONTAINER_EXTRA_LIFETIME_SEC = 60;

    private static final Logger log = LoggerFactory.getLogger(Sessions.class);

    private final SessionSandbox sandbox;
    private final SessionRepository sessionRows;
    private final Map<String, Environment> environments;
    private final String workerId;
    private final int maxSessions;
    private final int maxWaitingExecs;
    private final long maxUploadBytes;

    /** The sessions whose container is running. */
    private final Map<UUID, Held> held = new ConcurrentHashMap<>();

    /** The sessions whose container is being started. Guarded by "this". */
    private final Set<UUID> starting = new HashSet<>();

    /** Guarded by "this". */
    private boolean shuttingDown;

    /** Whether a session check is running, so that two never overlap. */
    private final AtomicBoolean checking = new AtomicBoolean();

    public Sessions(
            SessionSandbox sandbox,
            SessionRepository sessionRows,
            SandboxProperties sandboxProperties,
            WorkerProperties workerProperties) {
        this.sandbox = sandbox;
        this.sessionRows = sessionRows;
        this.environments = sandboxProperties.sessions().environments();
        this.workerId = workerProperties.id();
        this.maxSessions = workerProperties.maxSessions();
        this.maxWaitingExecs = workerProperties.maxWaitingExecs();
        // A larger file could never fit in /workspace.
        this.maxUploadBytes = sandboxProperties.sessions().workspaceMb() * 1024L * 1024L;
    }

    // ---- starting ---------------------------------------------------------------------------

    /**
     * Starts the session's container and holds the session. Returns once the container runs.
     *
     * @throws InvalidSessionRequestException if the environment is unknown or a limit is below 1
     * @throws AlreadyStartedException if this worker is already starting or holding this session
     * @throws NoRoomException if this worker already holds max-sessions, or is shutting down
     * @throws StartFailedException if the container could not be started
     */
    public StartSessionResponse start(StartSessionRequest request) {
        validate(request);
        UUID id = request.sessionId();
        takePlace(id);

        Held session = new Held(request, Instant.now());
        String containerId;
        try {
            containerId = sandbox.start(new SessionSpec(
                    id,
                    workerId,
                    request.environment(),
                    request.cpuMillicores(),
                    request.memoryMb(),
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
                || request.idleTimeoutSec() < 1
                || request.maxLifetimeSec() < 1) {
            throw new InvalidSessionRequestException(
                    "cpuMillicores, memoryMb, idleTimeoutSec and maxLifetimeSec must all be at least 1");
        }
    }

    /** Counts the session against this worker's room while its container starts. */
    private synchronized void takePlace(UUID id) {
        if (held.containsKey(id) || starting.contains(id)) {
            throw new AlreadyStartedException(id);
        }
        if (shuttingDown) {
            throw new NoRoomException("Worker " + workerId + " is shutting down");
        }
        if (held.size() + starting.size() >= maxSessions) {
            throw new NoRoomException(
                    "Worker " + workerId + " already holds " + maxSessions + " session(s), as many as it may");
        }
        starting.add(id);
    }

    // ---- execs ------------------------------------------------------------------------------

    /**
     * Runs one exec in the session and returns once it has ended, whatever its exit code. Waits
     * first while earlier execs of the session run.
     *
     * @throws NotHeldHereException if this worker does not hold the session and it has not ended
     * @throws InvalidSessionRequestException if the session's environment has no such exec
     *     language, or the request breaks another rule
     * @throws SessionBusyException if one exec is running and max-waiting-execs are waiting
     * @throws SessionEndedException if the session has ended, or ends while this exec waits or runs
     */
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
        return onFiles(id, () -> sandbox.listFiles(id));
    }

    /** @throws MissingFileException if there is no file at the path */
    public WorkspaceFile fileInfo(UUID id, String path) {
        return onFiles(id, () -> sandbox.fileInfo(id, path));
    }

    /**
     * Writes exactly as many bytes as the file had when {@link #fileInfo} looked, because that
     * length has already gone to the client. A file that grew since is cut there.
     *
     * @throws IOException if the file got shorter since
     */
    public void readFile(UUID id, WorkspaceFile file, OutputStream target) throws IOException {
        long read = onFiles(id, () -> sandbox.readFile(id, file.path(), new CappedOutputStream(target, file.size())));
        if (read < file.size()) {
            throw new IOException(file.path() + " got shorter while it was read");
        }
    }

    /**
     * Writes the stream to the file, creating its folders and replacing a file already there.
     *
     * @throws UploadTooLargeException if the stream is larger than all of /workspace, or does not
     *     fit in the space left there
     */
    public WorkspaceFile writeFile(UUID id, String path, InputStream content) {
        long size = onFiles(id, () -> sandbox.writeFile(id, path, content, maxUploadBytes));
        return new WorkspaceFile(WorkspacePaths.normalize(path), WorkspaceFile.Type.FILE, size, Instant.now());
    }

    /**
     * Runs one file operation on a session this worker holds, with the same 404 and 409 as an
     * exec, and turns the sandbox's exceptions into this worker's.
     */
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
            T result = work.run();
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
        T run() throws SandboxException;
    }

    // ---- ending -----------------------------------------------------------------------------

    /**
     * Removes the session's container and forgets the session. An exec still running in it is
     * stopped, and it gets 409 CLOSED like the execs waiting. Does not write the row: the API has
     * already ended it as CLOSED. Does nothing more when this worker does not hold the session.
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
     * Ends the sessions that are due. First drops the sessions whose row the API has ended. Then,
     * for each session still held: past its maximum lifetime it ends as MAX_LIFETIME, even with an
     * exec running; with no exec running or waiting for longer than its idle timeout it ends as
     * IDLE_TIMEOUT; with its container not running it ends as CRASHED.
     *
     * <p>At a fixed rate, so each check runs on a thread of its own. Spring runs fixed-delay tasks
     * on its one scheduler thread, where a check stuck on a slow Docker would hold up the heartbeat
     * as well. A check that comes due while the last one still runs is skipped.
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
     * Drops the sessions whose row is no longer STARTING or ACTIVE, such as one the API ended as
     * CLOSED when its delete did not reach this worker, or as WORKER_LOST after a late heartbeat.
     * Removes the container and leaves the row as it is. A row that is missing altogether is left
     * to the idle and lifetime checks.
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

    /** On shutdown, ends every session as WORKER_LOST. Nobody could reach them afterwards. */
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

    /** For a session the caller has just marked as ended: removes it, then writes why. */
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

    /** Whether this worker holds the session, with its container running. */
    boolean holds(UUID id) {
        return held.containsKey(id);
    }

    /** How many execs of the session are running or waiting. 0 when the session is not held. */
    int execsInLine(UUID id) {
        Held session = held.get(id);
        return session == null ? 0 : session.execs.get();
    }

    private static List<String> sorted(Set<String> names) {
        return names.stream().sorted().toList();
    }

    /** What this worker knows about one session while it holds it. */
    private static final class Held {

        private final StartSessionRequest request;
        private final Instant createdAt;
        private volatile Instant lastUsedAt;

        /** Execs wait here for their turn. Fair, so they run in the order they came. */
        final ReentrantLock line = new ReentrantLock(true);

        /** The execs running or waiting. */
        final AtomicInteger execs = new AtomicInteger();

        /** The file operations running. A long download keeps the session from going idle. */
        final AtomicInteger fileOps = new AtomicInteger();

        /** Why the session ended. Null while it has not. The first reason set stays. */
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

        Instant idleUntil() {
            return lastUsedAt.plusSeconds(request.idleTimeoutSec());
        }

        void used(Instant now) {
            lastUsedAt = now;
        }

        SessionEndReason endReason() {
            return endReason.get();
        }

        /**
         * Ends the session for the given reason, unless it has already ended.
         *
         * @return true if this call ended it. Only that caller goes on to remove it.
         */
        boolean markEnded(SessionEndReason reason) {
            return endReason.compareAndSet(null, reason);
        }
    }
}
