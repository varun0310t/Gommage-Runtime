package io.gommage.worker.session;

import io.gommage.common.session.SessionEndReason;
import java.util.UUID;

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
