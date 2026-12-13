package io.gommage.worker.session;

/** There is no file at the path in the session's /workspace. 404, naming the path. */
class MissingFileException extends RuntimeException {

    private final String path;

    MissingFileException(String path, String message) {
        super(message);
        this.path = path;
    }

    String path() {
        return path;
    }
}
