package io.gommage.api.session;

/** One exec is running in the session and as many as may wait are already waiting. 429. */
public class SessionBusyException extends RuntimeException {

    public SessionBusyException(String message) {
        super(message);
    }
}
