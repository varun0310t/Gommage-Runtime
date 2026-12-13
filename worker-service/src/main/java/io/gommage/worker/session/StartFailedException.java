package io.gommage.worker.session;

import java.util.UUID;

class StartFailedException extends RuntimeException {

    StartFailedException(UUID id, Throwable cause) {
        super("Session " + id + " could not be started", cause);
    }
}
