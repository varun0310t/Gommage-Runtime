package io.gommage.worker;

import io.gommage.common.session.SessionEndReason;
import io.gommage.jobstore.JobRepository;
import io.gommage.jobstore.SessionRepository;
import io.gommage.sandbox.SandboxRunner;
import io.gommage.sandbox.SessionSandbox;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Deals with what this worker was doing when it last stopped without warning.
 *
 * <ul>
 *   <li>Jobs it was running would stay RUNNING for ever, so each one is failed as WORKER_LOST.
 *       Their leftover containers and files are removed by this worker's id, whatever the rows
 *       say: a job cancelled just as this worker died has ended in the database, but its
 *       container may still be there.
 *   <li>Sessions it held are gone with the process that held them, so their leftover containers
 *       are removed and their rows ended as WORKER_LOST.
 * </ul>
 *
 * <p>Both are found by this worker's id, which is why the id has to survive a restart. A worker
 * that stays away long enough has its jobs failed and its sessions ended by the API, once its
 * heartbeat stops; what it left on this machine stays there until it starts again.
 *
 * <p>Runs once all beans exist, before the Kafka listeners and the web server start and before
 * this worker registers, so it cannot catch a job or session this run has just taken.
 */
@Component
public class WorkerRecovery implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(WorkerRecovery.class);

    private final JobRepository jobs;
    private final SandboxRunner sandbox;
    private final OutputPublisher outputs;
    private final SessionRepository sessions;
    private final SessionSandbox sessionSandbox;
    private final String workerId;

    public WorkerRecovery(
            JobRepository jobs,
            SandboxRunner sandbox,
            OutputPublisher outputs,
            SessionRepository sessions,
            SessionSandbox sessionSandbox,
            WorkerProperties properties) {
        this.jobs = jobs;
        this.sandbox = sandbox;
        this.outputs = outputs;
        this.sessions = sessions;
        this.sessionSandbox = sessionSandbox;
        this.workerId = properties.id();
    }

    @Override
    public void afterSingletonsInstantiated() {
        failLostJobs();
        endLostSessions();
    }

    /** @return how many jobs were failed */
    public int failLostJobs() {
        Set<UUID> removed = sandbox.removeLeftovers(workerId);
        int failed = 0;
        for (UUID jobId : jobs.findRunningIdsOfWorker(workerId)) {
            failed += jobs.failAsLost(jobId, workerId, Instant.now());
            // A client may still be watching the job. This closes its stream.
            outputs.publishEnd(jobId);
        }
        if (failed > 0 || !removed.isEmpty()) {
            log.warn(
                    "Failed {} job(s) that worker {} was running when it last stopped, and removed {} leftover container(s)",
                    failed,
                    workerId,
                    removed.size());
        }
        return failed;
    }

    /** @return how many sessions were ended */
    public int endLostSessions() {
        Set<UUID> removed = sessionSandbox.removeLeftovers(workerId);
        int ended = sessions.endAllOfWorker(workerId, SessionEndReason.WORKER_LOST, Instant.now());
        if (ended > 0 || !removed.isEmpty()) {
            log.warn(
                    "Ended {} session(s) that worker {} held when it last stopped, and removed {} leftover container(s)",
                    ended,
                    workerId,
                    removed.size());
        }
        return ended;
    }
}
