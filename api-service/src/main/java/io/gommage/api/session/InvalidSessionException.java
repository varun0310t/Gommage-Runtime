package io.gommage.api.session;

/**
 * A session or exec request breaks a server rule, such as an unknown environment or exec
 * language, a limit that is too high, or code that is too large. 400.
 */
public class InvalidSessionException extends RuntimeException {

    public InvalidSessionException(String message) {
        super(message);
    }
}
