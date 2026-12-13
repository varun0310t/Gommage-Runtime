package io.gommage.worker.session;

import java.util.UUID;

class AlreadyStartedException extends RuntimeException {

    AlreadyStartedException(UUID id) {
        super("Session " + id + " is already starting or running on this worker");
    }
}
