package io.gommage.common.session;

import java.time.Instant;

/**
 * One entry in a session's /workspace.
 *
 * @param path relative to /workspace, such as data/sales.csv
 * @param size in bytes. For a link, the size of the link itself, not of what it points to.
 * @param modifiedAt when its content last changed
 */
public record WorkspaceFile(String path, Type type, long size, Instant modifiedAt) {

    public enum Type {
        FILE,
        FOLDER,
        /** A symbolic link. Reading it reads what it points to. */
        LINK,
        /** Anything else, such as a named pipe. It cannot be read. */
        OTHER
    }
}
