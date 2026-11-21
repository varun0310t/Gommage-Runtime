package io.gommage.api.session;

import java.util.UUID;

/** The session's container is still being started, so it cannot run an exec yet. 409. */
public class SessionStartingException extends RuntimeException {

    public SessionStartingException(UUID id) {
        super("Session " + id + " is still starting. Try again shortly.");
    }
}
