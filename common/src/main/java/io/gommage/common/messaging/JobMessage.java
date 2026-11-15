package io.gommage.common.messaging;

import java.util.UUID;

/**
 * "Run this job." Carries the id only: the code and limits stay in PostgreSQL, which remains the
 * single copy of the job.
 */
public record JobMessage(UUID jobId) {
}
