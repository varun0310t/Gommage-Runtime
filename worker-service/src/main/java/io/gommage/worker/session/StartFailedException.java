package io.gommage.worker.session;

import java.util.UUID;

/**
 * The session's container could not be started. 500. The cause can name host paths and Docker
 * internals, so it is logged and never sent back.
 */
class StartFailedException extends RuntimeException {

    StartFailedException(UUID id, Throwable cause) {
        super("Session " + id + " could not be started", cause);
    }
}
