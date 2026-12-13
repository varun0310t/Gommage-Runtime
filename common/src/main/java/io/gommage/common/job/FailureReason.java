package io.gommage.common.job;

public enum FailureReason {
    NON_ZERO_EXIT,
    OOM_KILLED,
    /** The sandbox failed, not the code: a container that could not be created, for one. */
    SANDBOX_ERROR,
    WORKER_LOST
}
