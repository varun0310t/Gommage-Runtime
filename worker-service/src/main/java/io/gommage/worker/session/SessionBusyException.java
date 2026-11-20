package io.gommage.worker.session;

import java.util.UUID;

/** One exec is running in the session and as many as may wait are already waiting. 429. */
class SessionBusyException extends RuntimeException {

    SessionBusyException(UUID id, int maxWaitingExecs) {
        super("Session " + id + " already has an exec running and " + maxWaitingExecs + " waiting. Try again later.");
    }
}
