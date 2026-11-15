package io.gommage.common.messaging;

import java.util.UUID;

/** A signal about one job, sent to every worker. */
public record JobControlMessage(UUID jobId, Action action) {

    public enum Action {
        /** Stop the job's container if this worker is running it. */
        CANCEL
    }
}
