package io.gommage.common.session;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The rules for a path to a file in a session's /workspace, as a client names it: relative to
 * /workspace, such as data/sales.csv. The API checks them before it passes a request on, and the
 * worker checks them again.
 *
 * <p>The file is read and written inside the session's container, as its unprivileged user, so a
 * path could only ever reach the container's own files. The rules keep it inside /workspace too,
 * so a client cannot even ask for anything else.
 */
public final class WorkspacePaths {

    /** Where a session's files are, inside its container. */
    public static final String WORKSPACE = "/workspace";

    /** The longest path a client may name. */
    public static final int MAX_LENGTH = 1024;

    private WorkspacePaths() {
    }

    /**
     * The path in its plain form: empty parts and "." parts are dropped, so "./data//sales.csv"
     * becomes "data/sales.csv".
     *
     * @throws InvalidWorkspacePathException if the path is blank, too long, absolute, contains ".."
     *     or the NUL character, or names /workspace itself
     */
    public static String normalize(String path) {
        if (path == null || path.isBlank()) {
            throw new InvalidWorkspacePathException("path must not be blank");
        }
        if (path.length() > MAX_LENGTH) {
            throw new InvalidWorkspacePathException("path must be at most " + MAX_LENGTH + " characters");
        }
        if (path.indexOf('\0') >= 0) {
            throw new InvalidWorkspacePathException("path must not contain the NUL character");
        }
        if (path.startsWith("/")) {
            throw new InvalidWorkspacePathException(
                    "path must be relative to " + WORKSPACE + ", such as data/sales.csv, but was " + path);
        }
        List<String> parts = new ArrayList<>();
        for (String part : path.split("/")) {
            if (part.equals("..")) {
                throw new InvalidWorkspacePathException("path must not contain \"..\", but was " + path);
            }
            if (!part.isEmpty() && !part.equals(".")) {
                parts.add(part);
            }
        }
        if (parts.isEmpty()) {
            throw new InvalidWorkspacePathException("path must name a file in " + WORKSPACE + ", but was " + path);
        }
        return String.join("/", parts);
    }

    /**
     * The path inside the container, such as /workspace/data/sales.csv.
     *
     * @throws InvalidWorkspacePathException as for {@link #normalize}
     */
    public static String inWorkspace(String path) {
        return WORKSPACE + "/" + normalize(path);
    }

    /**
     * The path as it goes in a URL, such as plots/my%20plot.png. Each part is encoded on its own, so
     * the slashes stay, and so is every character that means something in a URL: "?" and "#", and
     * ";", which Spring takes for the start of a path parameter and would cut off.
     *
     * @throws InvalidWorkspacePathException as for {@link #normalize}
     */
    public static String inUrl(String path) {
        return Arrays.stream(normalize(path).split("/"))
                // Form encoding, but a URL path takes %20 for a space, not "+".
                .map(part -> URLEncoder.encode(part, StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("/"));
    }
}
