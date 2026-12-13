package io.gommage.sandbox;

/** The container reached its lifetime, was removed or died. Treat the session as ended. */
public class SessionGoneException extends SandboxException {

    public SessionGoneException(String message, Throwable cause) {
        super(message, cause);
    }
}
