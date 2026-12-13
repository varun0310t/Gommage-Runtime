package io.gommage.common.session;

import java.time.Instant;

/**
 * @param path relative to /workspace, such as data/sales.csv
 * @param size for a link, the size of the link itself, not of what it points to
 */
public record WorkspaceFile(String path, Type type, long size, Instant modifiedAt) {

    public enum Type {
        FILE,
        FOLDER,
        /** Reading it reads what it points to. */
        LINK,
        /** Such as a named pipe. It cannot be read. */
        OTHER
    }
}
