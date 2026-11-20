package io.gommage.worker.session;

import io.gommage.common.session.SessionEndReason;
import java.util.UUID;

/** The session has ended, or ended while the exec waited or ran. 409, naming the reason. */
class SessionEndedException extends RuntimeException {

    private final SessionEndReason reason;

    SessionEndedException(UUID id, SessionEndReason reason) {
        super("Session " + id + " has ended: " + reason);
        this.reason = reason;
    }

    SessionEndReason reason() {
        return reason;
    }
}
