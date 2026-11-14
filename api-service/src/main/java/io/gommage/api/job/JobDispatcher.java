package io.gommage.api.job;

import jakarta.annotation.PreDestroy;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Runs submitted jobs on a fixed number of background threads, so at most that many containers
 * run at once. Jobs beyond that wait in line, in memory, and stay QUEUED until a thread is free.
 *
 * <p>This is the part a message queue and a separate worker service replace later.
 */
@Component
public class JobDispatcher {

    private static final Logger log = LoggerFactory.getLogger(JobDispatcher.class);

    /** How long shutdown waits for running jobs to stop and record their status. */
    private static final int SHUTDOWN_WAIT_SECONDS = 15;

    private final JobExecution execution;
    private final ExecutorService executor;

    public JobDispatcher(JobExecution execution, JobProperties properties) {
        this.execution = execution;
        AtomicInteger threadNumber = new AtomicInteger();
        this.executor = Executors.newFixedThreadPool(
                properties.maxConcurrent(), task -> new Thread(task, "job-" + threadNumber.incrementAndGet()));
    }

    /** Returns at once. The job runs when a thread is free. */
    public void dispatch(UUID jobId) {
        executor.execute(() -> {
            try {
                execution.run(jobId);
            } catch (RuntimeException e) {
                log.error("Job {} failed in an unexpected way", jobId, e);
            }
        });
    }

    /**
     * On shutdown, interrupts the running jobs. Each one removes its container and is recorded as
     * failed. Jobs still waiting in line are dealt with by {@link StaleJobRecovery} on the next
     * start.
     */
    @PreDestroy
    void stop() throws InterruptedException {
        executor.shutdownNow();
        if (!executor.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
            log.warn("Some jobs were still stopping after {} seconds", SHUTDOWN_WAIT_SECONDS);
        }
    }
}
