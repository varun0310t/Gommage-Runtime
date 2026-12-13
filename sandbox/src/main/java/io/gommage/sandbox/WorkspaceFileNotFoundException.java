package io.gommage.sandbox;

/**
 * There is no file to read at that path in the session's /workspace: nothing is there, or what is
 * there is a folder or something else that is not a file. The message says which, for the client.
 */
public class WorkspaceFileNotFoundException extends SandboxException {

    private final String path;

    public WorkspaceFileNotFoundException(String path, String message) {
        super(message);
        this.path = path;
    }

    /** The path the client asked for, relative to /workspace. */
    public String path() {
        return path;
    }
}
