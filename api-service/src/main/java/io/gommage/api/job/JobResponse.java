package io.gommage.api.job;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import java.time.Instant;
import java.util.UUID;

/** The result fields are null until the job has finished. failureReason is set only for FAILED. */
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
