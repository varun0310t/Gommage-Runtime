package io.gommage.worker.session;

/** Another worker may give the session's network, so it is a 503 like a full worker. */
class NetworkUnavailableException extends RuntimeException {

    NetworkUnavailableException(String message) {
        super(message);
    }
}
