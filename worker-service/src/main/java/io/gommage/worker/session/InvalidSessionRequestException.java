package io.gommage.worker.session;

/**
 * The request names an environment or exec language this worker does not have, or breaks another
 * rule. 400.
 */
class InvalidSessionRequestException extends RuntimeException {

    InvalidSessionRequestException(String message) {
        super(message);
    }
}
