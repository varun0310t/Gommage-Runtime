package io.gommage.worker.session;

class InvalidSessionRequestException extends RuntimeException {

    InvalidSessionRequestException(String message) {
        super(message);
    }
}
