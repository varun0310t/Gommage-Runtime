package io.gommage.api.mcp;

/**
 * The arguments of a tool call break a rule, such as code that is blank or a job id that is not a
 * UUID. The agent gets the message as a tool error, so it can fix its call and try again.
 */
class InvalidArgumentsException extends RuntimeException {

    InvalidArgumentsException(String message) {
        super(message);
    }
}
