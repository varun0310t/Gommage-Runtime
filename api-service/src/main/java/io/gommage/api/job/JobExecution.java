package io.gommage.api.job;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.sandbox.JobSpec;
import io.gommage.sandbox.SandboxException;
import io.gommage.sandbox.SandboxResult;
import io.gommage.sandbox.SandboxRunner;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Takes one job from QUEUED to a final status: claims it, runs it in the sandbox, stores the result. */
@Component
public class JobExecution {

    private static final Logger log = LoggerFactory.getLogger(JobExecution.class);

    private final JobRepository jobs;
    private final SandboxRunner sandbox;

    public JobExecution(JobRepository jobs, SandboxRunner sandbox) {
        this.jobs = jobs;
        this.sandbox = sandbox;
    }

    public void run(UUID jobId) {
        if (jobs.claim(jobId, Instant.now()) == 0) {
            log.info("Job {} is not QUEUED any more, skipping it", jobId);
            return;
        }
        Job job = jobs.findById(jobId).orElseThrow();
        log.info("Job {} is RUNNING", jobId);
        try {
            SandboxResult result = sandbox.run(new JobSpec(
                    jobId,
                    job.getLanguage(),
                    job.getCode(),
                    job.getStdin(),
                    job.getCpuMillicores(),
                    job.getMemoryMb(),
                    job.getTimeoutSec()));
            store(jobId, result);
        } catch (SandboxException | RuntimeException e) {
            // An interrupt here means the application is shutting down. Clearing the flag lets the
            // database write below go through; this thread ends right after.
            boolean shuttingDown = Thread.interrupted();
            FailureReason reason = shuttingDown ? FailureReason.WORKER_LOST : FailureReason.SANDBOX_ERROR;
            log.error("Job {} could not be run: {}", jobId, reason, e);
            // The cause can name host paths and Docker internals, so it goes to the log only.
            jobs.finish(jobId, JobStatus.FAILED, reason, null, null, null, false, null, Instant.now());
        }
    }

    private void store(UUID jobId, SandboxResult result) {
        if (result.outcome() == SandboxResult.Outcome.CANCELLED) {
            // The cancel request already wrote the CANCELLED status. Nothing is left to store.
            log.info("Job {} was cancelled and its container stopped", jobId);
            return;
        }
        JobStatus status;
        FailureReason failureReason = null;
        switch (result.outcome()) {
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
                status,
                failureReason,
                result.exitCode(),
                storable(result.stdout()),
                storable(result.stderr()),
                result.outputTruncated(),
                result.durationMs(),
                Instant.now());
        log.info(
                "Job {} is {}{} after {} ms{}",
                jobId,
                status,
                failureReason == null ? "" : " (" + failureReason + ")",
                result.durationMs(),
                written == 0 ? ", but was not RUNNING any more, so the result was dropped" : "");
    }

    /** PostgreSQL cannot store the NUL character in text, and a job is free to print one. */
    private static String storable(String output) {
        return output.replace('\0', '�');
    }
}
