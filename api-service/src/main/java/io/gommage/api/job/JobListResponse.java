package io.gommage.api.job;

import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.ListedJob;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;

public record JobListResponse(List<JobSummary> jobs, int page, int size, long totalJobs, int totalPages) {

    /** @param createdBy as in {@link JobResponse} */
    public record JobSummary(
            UUID id, JobStatus status, String language, String createdBy, Instant createdAt, Instant finishedAt) {
    }

    static JobListResponse from(Page<ListedJob> jobs) {
        List<JobSummary> summaries = jobs.getContent().stream()
                .map(job -> new JobSummary(
                        job.getId(),
                        job.getStatus(),
                        job.getLanguage(),
                        job.getCreatedBy(),
                        job.getCreatedAt(),
                        job.getFinishedAt()))
                .toList();
        return new JobListResponse(
                summaries, jobs.getNumber(), jobs.getSize(), jobs.getTotalElements(), jobs.getTotalPages());
    }
}
