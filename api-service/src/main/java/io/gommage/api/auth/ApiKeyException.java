package io.gommage.api.auth;

/** The message is for whoever manages the keys. */
public class ApiKeyException extends RuntimeException {

    public ApiKeyException(String message) {
        super(message);
    }
}
