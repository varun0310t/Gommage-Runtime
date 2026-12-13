package io.gommage.common.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class WorkspacePathsTests {

    @ParameterizedTest
    @CsvSource({
        "notes.txt,            /workspace/notes.txt",
        "data/sales.csv,       /workspace/data/sales.csv",
        "./data//sales.csv,    /workspace/data/sales.csv",
        "data/./sales.csv/,    /workspace/data/sales.csv",
        "a file with spaces,   /workspace/a file with spaces",
        "..hidden,             /workspace/..hidden",
    })
    void aPathInsideTheWorkspaceIsKeptInItsPlainForm(String path, String expected) {
        assertEquals(expected, WorkspacePaths.inWorkspace(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "/etc/passwd", "/workspace/a", "..", "../x", "a/../../b", "data/..", ".", "./", "//"})
    void aPathThatCouldLeaveTheWorkspaceOrNamesNoFileIsRefused(String path) {
        assertThrows(InvalidWorkspacePathException.class, () -> WorkspacePaths.inWorkspace(path));
    }

    @Test
    void aPathWithTheNulCharacterIsRefused() {
        assertThrows(InvalidWorkspacePathException.class, () -> WorkspacePaths.inWorkspace("a\0b"));
    }

    @Test
    void aPathMayBeAsLongAsTheLimitButNoLonger() {
        String longest = "x".repeat(WorkspacePaths.MAX_LENGTH);

        assertEquals("/workspace/" + longest, WorkspacePaths.inWorkspace(longest));
        assertThrows(InvalidWorkspacePathException.class, () -> WorkspacePaths.inWorkspace(longest + "x"));
    }
}
