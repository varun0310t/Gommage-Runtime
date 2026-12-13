package io.gommage.common.session;

/**
 * A path to a file in a session's /workspace breaks a rule of {@link WorkspacePaths}, or names
 * something that cannot be written there, such as a folder. The message says which, for the client.
 */
public class InvalidWorkspacePathException extends IllegalArgumentException {

    public InvalidWorkspacePathException(String message) {
        super(message);
    }
}
