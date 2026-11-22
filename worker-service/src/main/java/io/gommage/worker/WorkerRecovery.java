package io.gommage.worker;

import io.gommage.common.session.SessionEndReason;
import io.gommage.jobstore.JobRepository;
import io.gommage.jobstore.SessionRepository;
import io.gommage.sandbox.SandboxRunner;
import io.gommage.sandbox.SessionSandbox;
import java.time.Instant;
import java.util.List;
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
 *   <li>Jobs it was running would stay RUNNING for ever, so each one is failed as WORKER_LOST and
 *       its leftover container and files are removed.
 *   <li>Sessions it held are gone with the process that held them, so their leftover containers
 *       are removed and their rows ended as WORKER_LOST.
 * </ul>
 *
 * <p>Both are found by this worker's id, which is why the id has to survive a restart. A worker
 * that never comes back leaves its jobs RUNNING; catching those needs a reaper planned for later.
 * Its sessions are ended by the API once its heartbeat stops.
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
        List<UUID> lost = jobs.findRunningIdsOfWorker(workerId);
        int failed = 0;
        for (UUID jobId : lost) {
            sandbox.cleanUp(jobId);
            failed += jobs.failAsLost(jobId, workerId, Instant.now());
            // A client may still be watching the job. This closes its stream.
            outputs.publishEnd(jobId);
        }
        if (failed > 0) {
            log.warn("Failed {} job(s) that worker {} was running when it last stopped", failed, workerId);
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
