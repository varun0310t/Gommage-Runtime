package io.gommage.worker;

import io.gommage.jobstore.JobRepository;
import io.gommage.sandbox.SandboxRunner;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Deals with the jobs this worker was running when it last stopped without warning. Nobody is
 * running them any more, so they would stay RUNNING for ever. On startup each one is failed as
 * WORKER_LOST and its leftover container and files are removed.
 *
 * <p>The jobs are found by this worker's id, which is why the id has to survive a restart. A
 * worker that never comes back leaves its jobs RUNNING; catching those needs the heartbeat and
 * reaper planned for later.
 *
 * <p>Runs once all beans exist and before the Kafka listeners start, so it cannot catch a job
 * this run has just claimed.
 */
@Component
public class WorkerRecovery implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(WorkerRecovery.class);

    private final JobRepository jobs;
    private final SandboxRunner sandbox;
    private final OutputPublisher outputs;
    private final String workerId;

    public WorkerRecovery(
            JobRepository jobs, SandboxRunner sandbox, OutputPublisher outputs, WorkerProperties properties) {
        this.jobs = jobs;
        this.sandbox = sandbox;
        this.outputs = outputs;
        this.workerId = properties.id();
    }

    @Override
    public void afterSingletonsInstantiated() {
        failLostJobs();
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
}
