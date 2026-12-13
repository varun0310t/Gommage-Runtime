package io.gommage.api.session;

/** The message is for the client. The cause can name hosts and ports, so it is only logged. */
public class NoWorkerAvailableException extends RuntimeException {

    public NoWorkerAvailableException(String message) {
        super(message);
    }

    public NoWorkerAvailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
