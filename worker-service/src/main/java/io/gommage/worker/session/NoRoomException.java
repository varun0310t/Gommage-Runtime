package io.gommage.worker.session;

/** This worker already holds as many sessions as it may, or is shutting down. 503. */
class NoRoomException extends RuntimeException {

    NoRoomException(String message) {
        super(message);
    }
}
