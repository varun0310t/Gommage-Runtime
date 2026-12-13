package io.gommage.sandbox;

/** A fault in the sandbox, not in the code it runs. */
public class SandboxException extends Exception {

    public SandboxException(String message) {
        super(message);
    }

    public SandboxException(String message, Throwable cause) {
        super(message, cause);
    }
}
