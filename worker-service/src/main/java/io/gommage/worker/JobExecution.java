package io.gommage.worker;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import io.gommage.sandbox.JobSpec;
import io.gommage.sandbox.SandboxException;
import io.gommage.sandbox.SandboxResult;
import io.gommage.sandbox.SandboxRunner;
import io.gommage.worker.OutputPublisher.JobOutput;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.stereotype.Component;

/**
 * Takes one job from QUEUED to a final status: claims it, runs it in the sandbox, stores the
 * result. While the job runs, its output is also sent on for anyone watching it live.
 */
@Component
public class JobExecution implements ApplicationListener<ContextClosedEvent> {

    private static final Logger log = LoggerFactory.getLogger(JobExecution.class);

    private final JobRepository jobs;
    private final SandboxRunner sandbox;
    private final OutputPublisher outputs;
    private final String workerId;

    /** The jobs this worker is running right now. */
    private final Set<UUID> running = ConcurrentHashMap.newKeySet();

    private volatile boolean shuttingDown;

    public JobExecution(
            JobRepository jobs, SandboxRunner sandbox, OutputPublisher outputs, WorkerProperties properties) {
        this.jobs = jobs;
        this.sandbox = sandbox;
        this.outputs = outputs;
        this.workerId = properties.id();
    }

    /**
     * Runs the job, unless it is not QUEUED any more. That happens when Kafka delivers a job a
     * second time, when another worker already took it, or when it was cancelled while waiting.
     * In all three cases the claim changes no rows and the job is skipped.
     *
     * @throws IllegalStateException if this worker is shutting down. The message then stays
     *     unconfirmed and Kafka delivers it again later.
     */
    public void run(UUID jobId) {
        if (shuttingDown) {
            throw new IllegalStateException("Worker is shutting down, job " + jobId + " was not started");
        }
        if (jobs.claim(jobId, workerId, Instant.now()) == 0) {
            log.info("Job {} is not QUEUED any more, skipping it", jobId);
            return;
        }
        running.add(jobId);
        log.info("Job {} is RUNNING", jobId);
        JobOutput output = outputs.open(jobId);
        try {
            Job job = jobs.findById(jobId).orElseThrow();
            SandboxResult result = sandbox.run(
                    new JobSpec(
                            jobId,
                            job.getLanguage(),
                            job.getCode(),
                            job.getStdin(),
                            job.getCpuMillicores(),
                            job.getMemoryMb(),
                            job.getTimeoutSec()),
                    output);
            // Sends the last of the output, before the end of the job is announced.
            output.close();
            store(jobId, result);
        } catch (SandboxException | RuntimeException e) {
            // An interrupted thread cannot use the database either, so the flag is set aside for
            // the write below and restored after it.
            boolean interrupted = Thread.interrupted();
            FailureReason reason =
                    interrupted || shuttingDown ? FailureReason.WORKER_LOST : FailureReason.SANDBOX_ERROR;
            log.error("Job {} could not be run: {}", jobId, reason, e);
            output.close();
            // The cause can name host paths and Docker internals, so it goes to the log only.
            fail(jobId, reason);
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        } finally {
            output.close();
            running.remove(jobId);
        }
    }

    /**
     * On shutdown, stops the jobs that are running. Each one is recorded as failed with
     * WORKER_LOST before the application has finished closing.
     */
    @Override
    public void onApplicationEvent(ContextClosedEvent event) {
        shuttingDown = true;
        for (UUID jobId : running) {
            log.warn("Stopping job {} because the worker is shutting down", jobId);
            sandbox.kill(jobId);
        }
    }

    private void store(UUID jobId, SandboxResult result) {
        JobStatus status;
        FailureReason failureReason = null;
        switch (result.outcome()) {
            case CANCELLED -> {
                if (shuttingDown) {
                    fail(jobId, FailureReason.WORKER_LOST);
                } else {
                    // The cancel request already wrote the CANCELLED status and announced the
                    // end of the job. Nothing is left to do.
                    log.info("Job {} was cancelled and its container stopped", jobId);
                }
                return;
            }
            case TIMED_OUT -> status = JobStatus.TIMED_OUT;
            case OOM_KILLED -> {
                status = JobStatus.FAILED;
                failureReason = FailureReason.OOM_KILLED;
            }
            default -> {
                status = result.exitCode() == 0 ? JobStatus.SUCCEEDED : JobStatus.FAILED;
                failureReason = result.exitCode() == 0 ? null : FailureReason.NON_ZERO_EXIT;
            }
        }
        int written = jobs.finish(
                jobId,
                workerId,
                status,
                failureReason,
                result.exitCode(),
                storable(result.stdout()),
                storable(result.stderr()),
                result.outputTruncated(),
                result.durationMs(),
                Instant.now());
        outputs.publishEnd(jobId);
        log.info(
                "Job {} is {}{} after {} ms{}",
                jobId,
                status,
                failureReason == null ? "" : " (" + failureReason + ")",
                result.durationMs(),
                written == 0 ? ", but was not RUNNING any more, so the result was dropped" : "");
    }

    private void fail(UUID jobId, FailureReason reason) {
        jobs.finish(jobId, workerId, JobStatus.FAILED, reason, null, null, null, false, null, Instant.now());
        outputs.publishEnd(jobId);
    }

    /** PostgreSQL cannot store the NUL character in text, and a job is free to print one. */
    private static String storable(String output) {
        return output.replace('\0', '�');
    }
}
