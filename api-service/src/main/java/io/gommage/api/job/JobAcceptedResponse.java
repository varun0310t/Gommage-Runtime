package io.gommage.api.job;

import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import java.util.UUID;

public record JobAcceptedResponse(UUID id, JobStatus status) {

    static JobAcceptedResponse from(Job job) {
        return new JobAcceptedResponse(job.getId(), job.getStatus());
    }
}
