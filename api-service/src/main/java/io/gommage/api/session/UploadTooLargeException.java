package io.gommage.api.session;

/** The upload is larger than one may be, or does not fit in the space left in the session. 413. */
public class UploadTooLargeException extends RuntimeException {

    public UploadTooLargeException(String message) {
        super(message);
    }
}
