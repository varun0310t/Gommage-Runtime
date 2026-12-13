package io.gommage.common.session;

/** Its message is written for the client, who can fix the path. */
public class InvalidWorkspacePathException extends IllegalArgumentException {

    public InvalidWorkspacePathException(String message) {
        super(message);
    }
}
