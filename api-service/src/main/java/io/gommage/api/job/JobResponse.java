package io.gommage.api.job;

import io.gommage.common.job.JobStatus;
import java.time.Instant;
import java.util.UUID;

/** The body of GET /api/v1/jobs/{id}: the job's status and, once it has finished, its result. */
public record JobResponse(
        UUID id,
        JobStatus status,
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
