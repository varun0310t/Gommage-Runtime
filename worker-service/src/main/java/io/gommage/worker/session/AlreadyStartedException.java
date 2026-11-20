package io.gommage.worker.session;

import java.util.UUID;

/** A start for a session this worker is already starting or holds. 409. */
class AlreadyStartedException extends RuntimeException {

    AlreadyStartedException(UUID id) {
        super("Session " + id + " is already starting or running on this worker");
    }
}
