package io.gommage.api.mcp;

import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.ListedJob;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;

/** One page of jobs, without their output. Null fields are left out of the answer. */
public record JobListResult(List<JobSummary> jobs, int page, int totalPages, long totalJobs) {

    /** @param createdBy the name of the key the job was submitted with */
    public record JobSummary(
            UUID jobId, JobStatus status, String language, String createdBy, Instant createdAt, Instant finishedAt) {
    }

    static JobListResult of(Page<ListedJob> jobs) {
        List<JobSummary> summaries = jobs.getContent().stream()
                .map(job -> new JobSummary(
                        job.getId(),
                        job.getStatus(),
                        job.getLanguage(),
                        job.getCreatedBy(),
                        job.getCreatedAt(),
                        job.getFinishedAt()))
                .toList();
        return new JobListResult(summaries, jobs.getNumber(), jobs.getTotalPages(), jobs.getTotalElements());
    }
}
