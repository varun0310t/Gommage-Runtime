package io.gommage.common.messaging;

import java.util.UUID;

/** Only the id: the code and limits stay in PostgreSQL, the one copy of the job. */
public record JobMessage(UUID jobId) {
}
