package io.gommage.worker.session;

import java.util.UUID;

/** This worker does not hold the session, and the session has not ended. 404. */
class NotHeldHereException extends RuntimeException {

    NotHeldHereException(UUID id) {
        super("Session " + id + " is not held by this worker");
    }
}
