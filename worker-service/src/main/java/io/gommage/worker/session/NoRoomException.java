package io.gommage.worker.session;

class NoRoomException extends RuntimeException {

    NoRoomException(String message) {
        super(message);
    }
}
