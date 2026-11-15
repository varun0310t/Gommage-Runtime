package io.gommage.api.job;

import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;

/** The body of GET /api/v1/jobs: one page of jobs, without their code or output. */
public record JobListResponse(List<JobSummary> jobs, int page, int size, long totalJobs, int totalPages) {

    public record JobSummary(UUID id, JobStatus status, String language, Instant createdAt, Instant finishedAt) {
    }

    static JobListResponse from(Page<Job> jobs) {
        List<JobSummary> summaries = jobs.getContent().stream()
                .map(job -> new JobSummary(
                        job.getId(), job.getStatus(), job.getLanguage(), job.getCreatedAt(), job.getFinishedAt()))
                .toList();
        return new JobListResponse(
                summaries, jobs.getNumber(), jobs.getSize(), jobs.getTotalElements(), jobs.getTotalPages());
    }
}
