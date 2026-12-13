package io.gommage.api.session;

public class SessionFileNotFoundException extends RuntimeException {

    public SessionFileNotFoundException(String message) {
        super(message);
    }
}
