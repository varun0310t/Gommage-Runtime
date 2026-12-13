package io.gommage.worker.session;

import java.util.UUID;

class SessionBusyException extends RuntimeException {

    SessionBusyException(UUID id, int maxWaitingExecs) {
        super("Session " + id + " already has an exec running and " + maxWaitingExecs + " waiting. Try again later.");
    }
}
