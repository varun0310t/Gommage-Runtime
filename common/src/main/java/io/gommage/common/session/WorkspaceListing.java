package io.gommage.common.session;

import java.util.List;

/**
 * The entries in a session's /workspace, sorted by path.
 *
 * @param truncated true when there were more entries than a listing holds, and some were left out
 */
public record WorkspaceListing(List<WorkspaceFile> files, boolean truncated) {

    /** The most entries a listing holds. */
    public static final int MAX_ENTRIES = 1000;

    public WorkspaceListing {
        files = List.copyOf(files);
    }
}
