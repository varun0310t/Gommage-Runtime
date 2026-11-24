package io.gommage.api.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import java.util.UUID;

/**
 * What run_code and get_job answer with: a job's status and, once it has ended, its result.
 *
 * <p>Fields that do not apply are left out, to keep the answer short for the agent. A job that has
 * not ended has only jobId, status and note. failureReason is there only for a FAILED job.
 *
 * @param note only for a job that has not ended: how to get its result
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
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
