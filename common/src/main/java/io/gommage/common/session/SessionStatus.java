package io.gommage.common.session;

/**
 * The states of a session. A session only moves forward: STARTING, then ACTIVE, then ENDED, or
 * straight from STARTING to ENDED when its container could not be started.
 */
public enum SessionStatus {
    /** A worker has been picked and is starting the container. Execs are not accepted yet. */
    STARTING,
    /** The container is running and accepts execs. */
    ACTIVE,
    /** The container is gone for good. The end reason says why. */
    ENDED;

    /** Whether the session has ended, however it ended. */
    public boolean isFinal() {
        return this == ENDED;
    }
}
