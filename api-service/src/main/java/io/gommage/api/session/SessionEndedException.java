package io.gommage.api.session;

import io.gommage.common.session.SessionEndReason;
import java.util.UUID;

/**
 * The session has ended, or ended while the exec waited or ran. 409, with the reason as
 * "endReason" in the problem body.
 */
public class SessionEndedException extends RuntimeException {

    private final SessionEndReason reason;

    public SessionEndedException(UUID id, SessionEndReason reason) {
        super("Session " + id + " has ended" + (reason == null ? "" : ": " + reason));
        this.reason = reason;
    }

    /** Why it ended. Null when that is not known. */
    public SessionEndReason reason() {
        return reason;
    }
}
