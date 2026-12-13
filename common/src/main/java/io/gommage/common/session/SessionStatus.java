package io.gommage.common.session;

/** Only moves forward: STARTING, ACTIVE, ENDED, or straight from STARTING to ENDED. */
public enum SessionStatus {
    /** Its container is being started. Execs are not taken yet. */
    STARTING,
    ACTIVE,
    ENDED;

    public boolean isFinal() {
        return this == ENDED;
    }
}
