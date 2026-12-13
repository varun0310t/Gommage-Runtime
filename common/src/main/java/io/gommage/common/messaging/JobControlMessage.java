package io.gommage.common.messaging;

import java.util.UUID;

public record JobControlMessage(UUID jobId, Action action) {

    public enum Action {
        /** Only the worker running the job acts on it. */
        CANCEL
    }
}
