package io.gommage.sandbox;

/** The sandbox could not run a job. This is a fault in the sandbox, not in the job's code. */
public class SandboxException extends Exception {

    public SandboxException(String message) {
        super(message);
    }

    public SandboxException(String message, Throwable cause) {
        super(message, cause);
    }
}
