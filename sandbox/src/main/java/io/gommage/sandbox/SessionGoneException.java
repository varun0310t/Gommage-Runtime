package io.gommage.sandbox;

/**
 * The session's container is not running any more, so nothing more can run in it. It reached its
 * lifetime, was removed, or died. The caller should treat the session as ended.
 */
public class SessionGoneException extends SandboxException {

    public SessionGoneException(String message, Throwable cause) {
        super(message, cause);
    }
}
