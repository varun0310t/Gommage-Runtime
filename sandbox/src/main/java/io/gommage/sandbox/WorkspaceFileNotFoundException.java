package io.gommage.sandbox;

/** Also for a folder, or anything else that is not a file. The message is written for the client. */
public class WorkspaceFileNotFoundException extends SandboxException {

    private final String path;

    public WorkspaceFileNotFoundException(String path, String message) {
        super(message);
        this.path = path;
    }

    public String path() {
        return path;
    }
}
