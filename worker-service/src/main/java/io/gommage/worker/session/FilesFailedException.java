package io.gommage.worker.session;

import java.util.UUID;

class FilesFailedException extends RuntimeException {

    FilesFailedException(UUID id, Throwable cause) {
        super("Could not work on the files of session " + id, cause);
    }
}
