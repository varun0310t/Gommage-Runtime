package io.gommage.api.session;

import io.gommage.api.auth.Caller;
import io.gommage.api.auth.FilesKeys;
import io.gommage.api.worker.WorkersProperties;
import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.common.session.InvalidWorkspacePathException;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.common.session.StartSessionResponse;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import io.gommage.common.session.WorkspacePaths;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import io.gommage.jobstore.Worker;
import io.gommage.jobstore.WorkerAccess;
import io.gommage.jobstore.WorkerLoad;
import io.gommage.jobstore.WorkerRepository;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The row is inserted as STARTING, naming the worker, before the worker is called, so the place it
 * takes there counts at once. Every change to it is a conditional update, so when the API and a
 * worker both end a session, the first reason stays.
 *
 * <p>Files are streamed through, never held whole in memory.
 */
@Service
public class SessionService {

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    private final SessionRepository sessions;
    private final WorkerRepository workers;
    private final WorkerClient workerClient;
    private final SessionProperties properties;
    private final Duration workerGoneAfter;
    private final long maxFileBytes;

    public SessionService(
            SessionRepository sessions,
            WorkerRepository workers,
            WorkerClient workerClient,
            SessionProperties properties,
            WorkersProperties workersProperties) {
        this.sessions = sessions;
        this.workers = workers;
        this.workerClient = workerClient;
        this.properties = properties;
        this.workerGoneAfter = workersProperties.goneAfter();
        this.maxFileBytes = properties.maxFileMb() * 1024L * 1024L;
    }

    /**
     * On the live worker with the most memory left, among those that give the environment's network
     * and have a place and the memory for this session's size. Two API instances can both pick a
     * worker with room for one; the worker then refuses the second, which ends as START_FAILED and
     * gets 503.
     */
    public Session create(Caller caller, CreateSessionRequest request) {
        String environment = request.environment();
        SessionProperties.Environment settings = properties.environments().get(environment);
        if (settings == null) {
            throw new InvalidSessionException("Unknown environment '" + environment + "'. Available: "
                    + new TreeSet<>(properties.environments().keySet()));
        }
        NetworkLevel network = settings.network();
        List<String> allowedHosts = settings.allowedHosts();
        String sizeName = request.size() == null ? properties.defaultSize() : request.size();
        SessionProperties.Size size = properties.sizes().get(sizeName);
        if (size == null) {
            throw new InvalidSessionException(
                    "Unknown size '" + sizeName + "'. Available: " + properties.sizes().keySet());
        }
        CreateSessionRequest.Limits asked = request.limits() == null
                ? new CreateSessionRequest.Limits(null, null)
                : request.limits();
        SessionProperties.Limits defaults = properties.defaultLimits();
        SessionProperties.Limits max = properties.maxLimits();
        int idleTimeoutSec = limit("limits.idleTimeoutSec", asked.idleTimeoutSec(), defaults.idleTimeoutSec(), max.idleTimeoutSec());
        int maxLifetimeSec = limit("limits.maxLifetimeSec", asked.maxLifetimeSec(), defaults.maxLifetimeSec(), max.maxLifetimeSec());

        // /workspace is held in memory too.
        int neededMemoryMb = size.memoryMb() + size.workspaceMb();
        Instant seenSince = Instant.now().minus(workerGoneAfter);
        WorkerLoad worker = workers.findWithRoom(seenSince, neededMemoryMb, network.orWider()).stream()
                .findFirst()
                .orElseThrow(() -> noWorkerFor(environment, network, sizeName, neededMemoryMb, seenSince));
        UUID id = sessions.save(new Session(
                        caller.accountId(),
                        caller.keyName(),
                        FilesKeys.newKey(),
                        environment,
                        network,
                        allowedHosts,
                        sizeName,
                        size.cpuMillicores(),
                        size.memoryMb(),
                        size.workspaceMb(),
                        size.processes(),
                        idleTimeoutSec,
                        maxLifetimeSec,
                        worker.getId()))
                .getId();

        String containerId;
        try {
            StartSessionResponse started = workerClient.start(
                    worker,
                    new StartSessionRequest(
                            id,
                            environment,
                            network,
                            allowedHosts,
                            size.cpuMillicores(),
                            size.memoryMb(),
                            size.workspaceMb(),
                            size.processes(),
                            idleTimeoutSec,
                            maxLifetimeSec));
            containerId = started == null ? null : started.containerId();
            if (containerId == null) {
                throw new WorkerCallException(201, "The answer named no container", null, null, null);
            }
        } catch (WorkerCallException e) {
            sessions.end(id, SessionEndReason.START_FAILED, Instant.now());
            log.warn("Worker {} could not start session {}", worker.getId(), id, e);
            // In case the container started after all, such as when the answer came too late.
            deleteQuietly(worker, id);
            throw new NoWorkerAvailableException("The session could not be started. Try again shortly.", e);
        }

        if (sessions.activate(id, containerId, Instant.now()) == 0) {
            // Ended while its container started, such as by the lost-worker check.
            deleteQuietly(worker, id);
            throw new SessionEndedException(id, get(caller, id).getEndReason());
        }
        return get(caller, id);
    }

    /** Full workers mean waiting. No live worker that gives the network at all means one must be set up. */
    private NoWorkerAvailableException noWorkerFor(
            String environment, NetworkLevel network, String sizeName, int neededMemoryMb, Instant seenSince) {
        if (network != NetworkLevel.OFF && !workers.existsByLastSeenAtAfterAndMaxNetworkIn(seenSince, network.orWider())) {
            return new NoWorkerAvailableException("No worker can give a " + environment
                    + " session network access right now. Try again shortly.");
        }
        return new NoWorkerAvailableException("No worker has room for a " + sizeName
                + " session (" + neededMemoryMb + " MB) right now. Try again shortly.");
    }

    public SessionSizes sizes() {
        return SessionSizes.of(properties);
    }

    public List<SessionEnvironment> environments() {
        return SessionEnvironment.of(properties);
    }

    /** @throws SessionNotFoundException also for another account's session, which nobody else may know about */
    @Transactional(readOnly = true)
    public Session get(Caller caller, UUID id) {
        return sessions.findByIdAndAccountId(id, caller.accountId())
                .orElseThrow(() -> new SessionNotFoundException(id));
    }

    /** The account's, newest first. A null status means every status. */
    @Transactional(readOnly = true)
    public Page<Session> list(Caller caller, SessionStatus status, int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return status == null
                ? sessions.findByAccountId(caller.accountId(), pageable)
                : sessions.findByAccountIdAndStatus(caller.accountId(), status, pageable);
    }

    /** The account's: first those that have not ended, then the others, the last to end first. */
    @Transactional(readOnly = true)
    public Page<Session> listRunningFirst(Caller caller, int page, int size) {
        Sort runningFirst = Sort.by(Sort.Order.desc("endedAt").nullsFirst(), Sort.Order.desc("createdAt"));
        return sessions.findByAccountId(caller.accountId(), PageRequest.of(page, size, runningFirst));
    }

    /** A session whose worker is gone ends here, as WORKER_LOST. */
    public ExecResult exec(Caller caller, UUID id, SessionExecRequest request) {
        Session session = get(caller, id);
        checkActive(session);
        SessionProperties.Environment environment = properties.environments().get(session.getEnvironment());
        Set<String> languages = environment == null ? Set.of() : environment.languages();
        if (!languages.contains(request.language())) {
            throw new InvalidSessionException("Session " + id + " cannot run '" + request.language() + "'. It can run: "
                    + new TreeSet<>(languages));
        }
        if (request.code().getBytes(StandardCharsets.UTF_8).length > properties.maxCodeBytes()) {
            throw new InvalidSessionException("code is larger than " + properties.maxCodeBytes() + " bytes");
        }
        int timeoutSec = limit(
                "timeoutSec", request.timeoutSec(), properties.execTimeout().defaultSec(), properties.execTimeout().maxSec());

        Worker worker = liveWorkerOf(session);
        try {
            return workerClient.exec(
                    worker, id, new ExecRequest(request.language(), request.code(), request.stdin(), timeoutSec));
        } catch (WorkerCallException e) {
            throw execFailed(id, worker, e);
        }
    }

    /** If the worker cannot be told, its own check removes the container once it sees the row has ended. */
    public void delete(Caller caller, UUID id) {
        Session session = get(caller, id);
        if (!session.getStatus().isFinal()) {
            sessions.end(id, SessionEndReason.CLOSED, Instant.now());
        }
        workers.findById(session.getWorkerId())
                .ifPresent(worker -> deleteQuietly(worker, id));
    }

    // ---- files ------------------------------------------------------------------------------

    /** Refuses a session that is not ACTIVE, or whose worker is gone, as {@link #exec} does. */
    public WorkspaceListing listFiles(Caller caller, UUID id) {
        Worker worker = workerOfActive(caller, id);
        try {
            return workerClient.listFiles(worker, id);
        } catch (WorkerCallException e) {
            throw fileCallFailed(id, worker, e);
        }
    }

    /** Everything that can be refused is refused before the receiver runs, before any byte of the file. */
    public <T> T download(Caller caller, UUID id, String path, FileReceiver<T> receiver) {
        String file = WorkspacePaths.normalize(path);
        Worker worker = workerOfActive(caller, id);
        try {
            return workerClient.download(worker, id, file, receiver);
        } catch (WorkerCallException e) {
            throw fileCallFailed(id, worker, e);
        }
    }

    /**
     * @param size -1 if not known
     * @throws InvalidWorkspacePathException also when a folder is in the way
     */
    public WorkspaceFile upload(Caller caller, UUID id, String path, long size, InputStream content) {
        String file = WorkspacePaths.normalize(path);
        if (size > maxFileBytes) {
            throw tooLarge();
        }
        Worker worker = workerOfActive(caller, id);
        CappedInputStream capped = new CappedInputStream(content, maxFileBytes);
        try {
            return workerClient.upload(worker, id, file, size, capped);
        } catch (WorkerCallException e) {
            if (capped.overflowed()) {
                throw tooLarge();
            }
            throw fileCallFailed(id, worker, e);
        }
    }

    private UploadTooLargeException tooLarge() {
        return new UploadTooLargeException(
                "The file is larger than " + properties.maxFileMb() + " MB, the most one upload may be");
    }

    private RuntimeException fileCallFailed(UUID id, Worker worker, WorkerCallException e) {
        return switch (e.status()) {
            // With a path the file is missing; without one the worker does not hold the session.
            case 404 -> e.path() != null ? new SessionFileNotFoundException(e.detail()) : lost(id);
            case 409 -> endedOnWorker(id, e);
            case 400 -> new InvalidWorkspacePathException(e.detail() != null ? e.detail() : "The worker refused the path");
            case 413 -> new UploadTooLargeException(e.detail() != null ? e.detail() : "The file does not fit in the session");
            default -> {
                log.warn("A file call for session {} failed on worker {}", id, worker.getId(), e);
                yield new NoWorkerAvailableException(
                        "The session's worker could not be reached or failed. Try again shortly.", e);
            }
        };
    }

    // ---- shared -----------------------------------------------------------------------------

    private static void checkActive(Session session) {
        if (session.getStatus() == SessionStatus.ENDED) {
            throw new SessionEndedException(session.getId(), session.getEndReason());
        }
        if (session.getStatus() == SessionStatus.STARTING) {
            throw new SessionStartingException(session.getId());
        }
    }

    private Worker workerOfActive(Caller caller, UUID id) {
        Session session = get(caller, id);
        checkActive(session);
        return liveWorkerOf(session);
    }

    /** If the worker's heartbeat is not recent, the session ends as WORKER_LOST. */
    private Worker liveWorkerOf(Session session) {
        Instant seenSince = Instant.now().minus(workerGoneAfter);
        Worker worker = workers.findById(session.getWorkerId()).orElse(null);
        if (worker == null || worker.getLastSeenAt().isBefore(seenSince)) {
            throw lost(session.getId());
        }
        return worker;
    }

    private RuntimeException execFailed(UUID id, Worker worker, WorkerCallException e) {
        return switch (e.status()) {
            case 409 -> endedOnWorker(id, e);
            case 429 -> new SessionBusyException(e.detail() != null
                    ? e.detail()
                    : "Session " + id + " has too many execs waiting. Try again later.");
            // The worker does not hold the session: it has started again since, without it.
            case 404 -> lost(id);
            case 400 -> new InvalidSessionException(e.detail() != null ? e.detail() : "The worker refused the exec");
            default -> {
                log.warn("An exec of session {} failed on worker {}", id, worker.getId(), e);
                yield new NoWorkerAvailableException(
                        "The session's worker could not be reached or failed. Try again shortly.", e);
            }
        };
    }

    /** The row's reason wins: the worker may not have written its own yet. */
    private SessionEndedException endedOnWorker(UUID id, WorkerCallException e) {
        Session row = sessions.findById(id).orElse(null);
        return new SessionEndedException(id, row != null && row.getStatus().isFinal() ? row.getEndReason() : e.endReason());
    }

    /** Ends the session as WORKER_LOST, unless it has already ended. Returns the 409 to answer with. */
    private SessionEndedException lost(UUID id) {
        sessions.end(id, SessionEndReason.WORKER_LOST, Instant.now());
        return new SessionEndedException(id, sessions.findById(id).orElseThrow().getEndReason());
    }

    private void deleteQuietly(WorkerAccess worker, UUID id) {
        try {
            workerClient.delete(worker, id);
        } catch (WorkerCallException e) {
            log.warn("Could not tell worker {} to remove session {}. Its own check will.", worker.getId(), id, e);
        }
    }

    private static int limit(String name, Integer asked, int defaultValue, int max) {
        if (asked == null) {
            return defaultValue;
        }
        if (asked > max) {
            throw new InvalidSessionException(name + " must be at most " + max);
        }
        return asked;
    }
}
