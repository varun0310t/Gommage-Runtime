package io.gommage.api.session;

/** There is no file at the path in the session's /workspace. 404. */
public class SessionFileNotFoundException extends RuntimeException {

    public SessionFileNotFoundException(String message) {
        super(message);
    }
}
