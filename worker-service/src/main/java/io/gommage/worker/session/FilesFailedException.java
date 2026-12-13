package io.gommage.worker.session;

import java.util.UUID;

/** The sandbox failed while working on the session's files. 500. */
class FilesFailedException extends RuntimeException {

    FilesFailedException(UUID id, Throwable cause) {
        super("Could not work on the files of session " + id, cause);
    }
}
