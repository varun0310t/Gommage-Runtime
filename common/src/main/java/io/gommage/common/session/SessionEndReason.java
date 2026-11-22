package io.gommage.common.session;

/** Why a session ended. Every ended session has exactly one. */
public enum SessionEndReason {
    /** The client deleted the session. */
    CLOSED,
    /** No exec came for longer than the session's idle timeout. */
    IDLE_TIMEOUT,
    /** The session reached its maximum lifetime. */
    MAX_LIFETIME,
    /** The worker holding the session stopped, or stopped sending heartbeats. */
    WORKER_LOST,
    /** The worker could not start the session's container, or could not be reached to do so. */
    START_FAILED,
    /** The container stopped although the session was still active. */
    CRASHED
}
