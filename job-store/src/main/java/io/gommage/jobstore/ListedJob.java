package io.gommage.jobstore;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import java.time.Instant;
import java.util.UUID;

/** What a list needs of a job. Its output, which can be 2 MB, is not read from the database. */
public interface ListedJob {

    UUID getId();

    String getCreatedBy();

    JobStatus getStatus();

    FailureReason getFailureReason();

    String getLanguage();

    String getCode();

    Integer getExitCode();

    Long getDurationMs();

    Instant getCreatedAt();

    Instant getFinishedAt();
}
