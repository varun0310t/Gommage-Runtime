package io.gommage.api.job;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import java.time.Instant;
import java.util.UUID;

/**
 * The body of GET /api/v1/jobs/{id}: the job's status and, once it has finished, its result.
 * failureReason is set only when the status is FAILED.
 */
public record JobResponse(
        UUID id,
        JobStatus status,
        FailureReason failureReason,
        Integer exitCode,
        String stdout,
        String stderr,
        boolean outputTruncated,
        Long durationMs,
        Long peakMemoryBytes,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt) {

    static JobResponse from(Job job) {
        return new JobResponse(
                job.getId(),
                job.getStatus(),
                job.getFailureReason(),
                job.getExitCode(),
                job.getStdout(),
                job.getStderr(),
                job.isOutputTruncated(),
                job.getDurationMs(),
                job.getPeakMemoryBytes(),
                job.getCreatedAt(),
                job.getStartedAt(),
                job.getFinishedAt());
    }
}
