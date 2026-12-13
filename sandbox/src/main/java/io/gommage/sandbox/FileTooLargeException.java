package io.gommage.sandbox;

/**
 * A file sent to a session is larger than an upload may be, or does not fit in the space left in
 * the session's /workspace. Nothing was written. The message says which, for the client.
 */
public class FileTooLargeException extends SandboxException {

    public FileTooLargeException(String message) {
        super(message);
    }
}
