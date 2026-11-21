package io.gommage.api.session;

import java.util.UUID;

/** There is no session with that id. 404. */
public class SessionNotFoundException extends RuntimeException {

    public SessionNotFoundException(UUID id) {
        super("Session " + id + " not found");
    }
}
