package io.gommage.worker.session;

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
