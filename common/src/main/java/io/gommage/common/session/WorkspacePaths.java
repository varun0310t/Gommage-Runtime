package io.gommage.common.session;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Files are read and written inside the container as its unprivileged user, so a path can only
 * ever reach the container's own files. These rules keep it inside /workspace as well. The API
 * checks them, and the worker again.
 */
public final class WorkspacePaths {

    public static final String WORKSPACE = "/workspace";

    public static final int MAX_LENGTH = 1024;

    private WorkspacePaths() {
    }

    /**
     * "./data//sales.csv" becomes "data/sales.csv".
     *
     * @throws InvalidWorkspacePathException if the path is blank, too long, absolute, contains ".."
     *     or NUL, or names /workspace itself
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

    /** Such as /workspace/data/sales.csv. */
    public static String inWorkspace(String path) {
        return WORKSPACE + "/" + normalize(path);
    }

    /**
     * Such as plots/my%20plot.png. Each part is encoded on its own, so the slashes stay. So is ";",
     * which Spring takes for the start of a path parameter and cuts off.
     */
    public static String inUrl(String path) {
        return Arrays.stream(normalize(path).split("/"))
                // Form encoding, but a URL path takes %20 for a space, not "+".
                .map(part -> URLEncoder.encode(part, StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("/"));
    }
}
