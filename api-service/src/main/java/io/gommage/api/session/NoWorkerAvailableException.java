package io.gommage.api.session;

/**
 * No live worker has room for a new session, or the worker a session is on cannot be reached or
 * failed. 503. The message is for the client; the cause, which can name hosts and ports, is only
 * logged.
 */
public class NoWorkerAvailableException extends RuntimeException {

    public NoWorkerAvailableException(String message) {
        super(message);
    }

    public NoWorkerAvailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
