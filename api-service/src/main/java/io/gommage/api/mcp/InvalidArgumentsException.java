package io.gommage.api.mcp;

/** The agent gets the message as a tool error, so it can fix its call and try again. */
class InvalidArgumentsException extends RuntimeException {

    InvalidArgumentsException(String message) {
        super(message);
    }
}
