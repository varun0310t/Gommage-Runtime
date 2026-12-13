package io.gommage.worker.session;

import java.util.UUID;

class NotHeldHereException extends RuntimeException {

    NotHeldHereException(UUID id) {
        super("Session " + id + " is not held by this worker");
    }
}
