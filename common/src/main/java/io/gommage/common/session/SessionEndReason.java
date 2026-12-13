package io.gommage.common.session;

public enum SessionEndReason {
    /** The client deleted it. */
    CLOSED,
    IDLE_TIMEOUT,
    MAX_LIFETIME,
    /** Its worker stopped, or stopped sending heartbeats. */
    WORKER_LOST,
    /** Its container could not be started, or its worker could not be reached to start it. */
    START_FAILED,
    /** Its container stopped by itself. */
    CRASHED
}
