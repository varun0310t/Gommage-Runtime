package io.gommage.api.website;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import java.time.Instant;
import java.util.UUID;

/** A job on its own page: as in the list, and what it was given and printed. */
record JobDetails(
        UUID id,
        String label,
        JobStatus status,
        FailureReason failureReason,
        Integer exitCode,
        String createdBy,
        Instant createdAt,
        Long durationMs,
        String language,
        int cpuMillicores,
        int memoryMb,
        int timeoutSec,
        String code,
        String stdin,
        String stdout,
        String stderr,
        boolean outputTruncated) {

    static JobDetails of(Job job) {
        return new JobDetails(
                job.getId(),
                JobRow.label(job.getCode()),
                job.getStatus(),
                job.getFailureReason(),
                job.getExitCode(),
                job.getCreatedBy(),
                job.getCreatedAt(),
                job.getDurationMs(),
                job.getLanguage(),
                job.getCpuMillicores(),
                job.getMemoryMb(),
                job.getTimeoutSec(),
                job.getCode(),
                job.getStdin(),
                job.getStdout(),
                job.getStderr(),
                job.isOutputTruncated());
    }
}
