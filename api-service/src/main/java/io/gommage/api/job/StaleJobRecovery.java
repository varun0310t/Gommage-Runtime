package io.gommage.api.job;

import io.gommage.sandbox.SandboxRunner;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * Deals with jobs a previous run of the application left unfinished. The line of waiting jobs
 * lives in memory, so a job that was QUEUED or RUNNING when the application stopped would stay
 * that way for ever. On startup each one is failed as WORKER_LOST and its leftover container and
 * files are removed.
 *
 * <p>Runs once all beans exist and before the web server accepts requests, so it cannot catch a
 * job submitted to this run.
 */
@Component
public class StaleJobRecovery implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(StaleJobRecovery.class);

    private final JobRepository jobs;
    private final SandboxRunner sandbox;

    public StaleJobRecovery(JobRepository jobs, SandboxRunner sandbox) {
        this.jobs = jobs;
        this.sandbox = sandbox;
    }

    @Override
    public void afterSingletonsInstantiated() {
        failStaleJobs();
    }

    /** @return how many jobs were failed */
    public int failStaleJobs() {
        List<UUID> unfinished = jobs.findUnfinishedIds();
        int failed = 0;
        for (UUID jobId : unfinished) {
            sandbox.cleanUp(jobId);
            failed += jobs.failAsLost(jobId, Instant.now());
        }
        if (failed > 0) {
            log.warn("Failed {} job(s) that were unfinished when the application last stopped", failed);
        }
        return failed;
    }
}
