package io.gommage.api.mcp;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import java.util.UUID;

/**
 * Null fields are left out of the answer. A job that has not ended has only jobId, status and note.
 *
 * @param note how to get the result of a job that has not ended
 */
public record JobResult(
        UUID jobId,
        JobStatus status,
        FailureReason failureReason,
        Integer exitCode,
        String stdout,
        String stderr,
        Boolean outputTruncated,
        Long durationMs,
        String note) {

    static JobResult of(Job job) {
        if (!job.getStatus().isFinal()) {
            return new JobResult(job.getId(), job.getStatus(), null, null, null, null, null, null,
                    "The job has not ended yet. Call get_job with its jobId to get the result.");
        }
        return new JobResult(
                job.getId(),
                job.getStatus(),
                job.getFailureReason(),
                job.getExitCode(),
                job.getStdout(),
                job.getStderr(),
                job.isOutputTruncated(),
                job.getDurationMs(),
                null);
    }
}
