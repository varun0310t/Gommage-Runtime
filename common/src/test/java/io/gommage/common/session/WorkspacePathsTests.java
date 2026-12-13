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
    @CsvSource(delimiter = '|', value = {
        "data/sales.csv            | data/sales.csv",
        "./plots//my plot.png      | plots/my%20plot.png",
        "a;b?c#d%e+f&g=h.txt       | a%3Bb%3Fc%23d%25e%2Bf%26g%3Dh.txt",
        "données/é.txt             | donn%C3%A9es/%C3%A9.txt",
    })
    void aPathGoesInAUrlWithEachPartEncodedOnItsOwn(String path, String expected) {
        assertEquals(expected, WorkspacePaths.inUrl(path));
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
