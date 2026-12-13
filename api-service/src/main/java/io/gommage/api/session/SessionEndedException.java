package io.gommage.api.session;

import io.gommage.common.session.SessionEndReason;
import java.util.UUID;

public class SessionEndedException extends RuntimeException {

    private final SessionEndReason reason;

    public SessionEndedException(UUID id, SessionEndReason reason) {
        super("Session " + id + " has ended" + (reason == null ? "" : ": " + reason));
        this.reason = reason;
    }

    /** Null when not known. */
    public SessionEndReason reason() {
        return reason;
    }
}
