package io.gommage.api.session;

import io.gommage.api.worker.WorkersProperties;
import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.common.session.StartSessionResponse;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import io.gommage.jobstore.Worker;
import io.gommage.jobstore.WorkerLoad;
import io.gommage.jobstore.WorkerRepository;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sessions as the client sees them. Places each new session on a worker, then sends its execs and
 * its delete to that worker over the worker's internal port.
 *
 * <p>The session's row is the API's: it is inserted as STARTING, naming the worker, before the
 * worker is called, so the place it takes there counts at once; it becomes ACTIVE once the
 * container runs, and ends as CLOSED when the client deletes it. Every change is a conditional
 * update, so when the API and a worker both end a session, the first reason stays.
 */
@Service
public class SessionService {

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    private final SessionRepository sessions;
    private final WorkerRepository workers;
    private final WorkerClient workerClient;
    private final SessionProperties properties;
    private final Duration workerGoneAfter;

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
    }

    /**
     * Starts a session on the live worker with the fewest sessions that has room for one more, and
     * returns it once its container runs.
     *
     * <p>Two API instances can both pick a worker with one place left. The worker then refuses the
     * second, which ends as START_FAILED and gets 503.
     *
     * @throws InvalidSessionException if the environment is unknown or a limit is too high
     * @throws NoWorkerAvailableException if no live worker has room, or the worker could not start it
     * @throws SessionEndedException if the session was ended while its container was starting
     */
    public Session create(CreateSessionRequest request) {
        String environment = request.environment();
        if (!properties.environments().containsKey(environment)) {
            throw new InvalidSessionException("Unknown environment '" + environment + "'. Available: "
                    + new TreeSet<>(properties.environments().keySet()));
        }
        CreateSessionRequest.Limits asked = request.limits() == null
                ? new CreateSessionRequest.Limits(null, null, null, null)
                : request.limits();
        SessionProperties.Limits defaults = properties.defaultLimits();
        SessionProperties.Limits max = properties.maxLimits();
        int cpuMillicores = limit("limits.cpuMillicores", asked.cpuMillicores(), defaults.cpuMillicores(), max.cpuMillicores());
        int memoryMb = limit("limits.memoryMb", asked.memoryMb(), defaults.memoryMb(), max.memoryMb());
        int idleTimeoutSec = limit("limits.idleTimeoutSec", asked.idleTimeoutSec(), defaults.idleTimeoutSec(), max.idleTimeoutSec());
        int maxLifetimeSec = limit("limits.maxLifetimeSec", asked.maxLifetimeSec(), defaults.maxLifetimeSec(), max.maxLifetimeSec());

        WorkerLoad worker = workers.findWithRoom(Instant.now().minus(workerGoneAfter)).stream()
                .findFirst()
                .orElseThrow(() -> new NoWorkerAvailableException(
                        "No worker has room for another session right now. Try again shortly."));
        UUID id = sessions.save(new Session(environment, cpuMillicores, memoryMb, idleTimeoutSec, maxLifetimeSec, worker.getId()))
                .getId();

        String containerId;
        try {
            StartSessionResponse started = workerClient.start(
                    worker.getBaseUrl(),
                    new StartSessionRequest(id, environment, cpuMillicores, memoryMb, idleTimeoutSec, maxLifetimeSec));
            containerId = started == null ? null : started.containerId();
            if (containerId == null) {
                throw new WorkerCallException(201, "The answer named no container", null, null);
            }
        } catch (WorkerCallException e) {
            sessions.end(id, SessionEndReason.START_FAILED, Instant.now());
            log.warn("Worker {} could not start session {}", worker.getId(), id, e);
            // In case the container started after all, such as when the answer came too late.
            deleteQuietly(worker.getId(), worker.getBaseUrl(), id);
            throw new NoWorkerAvailableException("The session could not be started. Try again shortly.", e);
        }

        if (sessions.activate(id, containerId, Instant.now()) == 0) {
            // Ended while its container started, such as by the lost-worker check.
            deleteQuietly(worker.getId(), worker.getBaseUrl(), id);
            throw new SessionEndedException(id, get(id).getEndReason());
        }
        return get(id);
    }

    @Transactional(readOnly = true)
    public Session get(UUID id) {
        return sessions.findById(id).orElseThrow(() -> new SessionNotFoundException(id));
    }

    /**
     * Runs one exec in the session on its worker and returns the result once the exec has ended.
     * Waits first while earlier execs of the session run.
     *
     * @throws SessionNotFoundException if there is no such session
     * @throws InvalidSessionException if the session's environment has no such exec language, the
     *     code is too large or the time limit too long
     * @throws SessionEndedException if the session has ended, or ends before the exec is done. A
     *     session whose worker is gone is ended here, as WORKER_LOST.
     * @throws SessionStartingException if the session's container is still being started
     * @throws SessionBusyException if as many execs as may wait are already waiting
     * @throws NoWorkerAvailableException if the worker could not be reached or failed
     */
    public ExecResult exec(UUID id, SessionExecRequest request) {
        Session session = get(id);
        if (session.getStatus() == SessionStatus.ENDED) {
            throw new SessionEndedException(id, session.getEndReason());
        }
        if (session.getStatus() == SessionStatus.STARTING) {
            throw new SessionStartingException(id);
        }
        Set<String> languages = properties.environments().getOrDefault(session.getEnvironment(), Set.of());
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
                    worker.getBaseUrl(), id, new ExecRequest(request.language(), request.code(), request.stdin(), timeoutSec));
        } catch (WorkerCallException e) {
            throw execFailed(id, worker, e);
        }
    }

    /**
     * Ends the session as CLOSED if it has not ended yet, and tells its worker to remove the
     * container. If the worker cannot be told, its own check removes the container once it sees
     * that the row has ended.
     *
     * @throws SessionNotFoundException if there is no such session
     */
    public void delete(UUID id) {
        Session session = get(id);
        if (!session.getStatus().isFinal()) {
            sessions.end(id, SessionEndReason.CLOSED, Instant.now());
        }
        workers.findById(session.getWorkerId())
                .ifPresent(worker -> deleteQuietly(worker.getId(), worker.getBaseUrl(), id));
    }

    /** The session's worker, if its heartbeat is recent. Otherwise the session ends as WORKER_LOST. */
    private Worker liveWorkerOf(Session session) {
        Instant seenSince = Instant.now().minus(workerGoneAfter);
        Worker worker = workers.findById(session.getWorkerId()).orElse(null);
        if (worker == null || worker.getLastSeenAt().isBefore(seenSince)) {
            throw lost(session.getId());
        }
        return worker;
    }

    /** What the client gets for an exec the worker did not run to the end. */
    private RuntimeException execFailed(UUID id, Worker worker, WorkerCallException e) {
        return switch (e.status()) {
            case 409 -> {
                // The session ended before the exec was done. The row's reason wins; the worker
                // may not have written its own yet.
                Session row = sessions.findById(id).orElse(null);
                yield new SessionEndedException(
                        id, row != null && row.getStatus().isFinal() ? row.getEndReason() : e.endReason());
            }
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

    /**
     * Ends the session as WORKER_LOST, unless it has already ended for another reason, and returns
     * the 409 to answer with.
     */
    private SessionEndedException lost(UUID id) {
        sessions.end(id, SessionEndReason.WORKER_LOST, Instant.now());
        return new SessionEndedException(id, get(id).getEndReason());
    }

    private void deleteQuietly(String workerId, String workerUrl, UUID id) {
        try {
            workerClient.delete(workerUrl, id);
        } catch (WorkerCallException e) {
            log.warn("Could not tell worker {} to remove session {}. Its own check will.", workerId, id, e);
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
