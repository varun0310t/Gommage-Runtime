package io.gommage.common.session;

import java.util.List;

/**
 * Sorted by path.
 *
 * @param truncated true when there were more than {@link #MAX_ENTRIES} and some were left out
 */
public record WorkspaceListing(List<WorkspaceFile> files, boolean truncated) {

    public static final int MAX_ENTRIES = 1000;

    public WorkspaceListing {
        files = List.copyOf(files);
    }
}
