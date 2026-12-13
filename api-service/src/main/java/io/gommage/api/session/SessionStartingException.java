package io.gommage.api.session;

import java.util.UUID;

public class SessionStartingException extends RuntimeException {

    public SessionStartingException(UUID id) {
        super("Session " + id + " is still starting. Try again shortly.");
    }
}
