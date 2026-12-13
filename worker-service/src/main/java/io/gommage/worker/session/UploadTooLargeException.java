package io.gommage.worker.session;

/** The upload is larger than one may be, or does not fit in the space left in /workspace. 413. */
class UploadTooLargeException extends RuntimeException {

    UploadTooLargeException(String message) {
        super(message);
    }
}
