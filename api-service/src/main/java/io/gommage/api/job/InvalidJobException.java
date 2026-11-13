package io.gommage.api.job;

/** A submitted job breaks a server rule, such as an unknown language or a limit that is too high. */
public class InvalidJobException extends RuntimeException {

    public InvalidJobException(String message) {
        super(message);
    }
}
