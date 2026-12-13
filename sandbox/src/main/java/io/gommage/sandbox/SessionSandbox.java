package io.gommage.sandbox;

import io.gommage.common.session.InvalidWorkspacePathException;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import io.gommage.common.session.WorkspacePaths;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Set;
import java.util.UUID;

/**
 * Only deals with the containers. When a session ends, and making its execs take turns, is up to
 * the caller: overlapping execs do run side by side.
 *
 * <p>Every method on a session throws {@link SessionGoneException} once its container has
 * stopped, and {@link SandboxException} when this sandbox is not running it.
 */
public interface SessionSandbox {

    /**
     * @return the container's id
     * @throws SandboxException if the container could not be started. Nothing is left behind.
     */
    String start(SessionSpec spec) throws SandboxException;

    default SandboxResult exec(UUID sessionId, ExecSpec spec) throws SandboxException {
        return exec(sessionId, spec, OutputListener.NONE);
    }

    /** Never CANCELLED. Processes it started in the background keep running after it has ended. */
    SandboxResult exec(UUID sessionId, ExecSpec spec, OutputListener listener) throws SandboxException;

    WorkspaceListing listFiles(UUID sessionId) throws SandboxException;

    /**
     * Follows a link to what it points to, as reading the path would.
     *
     * @param path under the rules of {@link WorkspacePaths}
     * @throws WorkspaceFileNotFoundException if nothing is there, or what is there is not a file
     */
    WorkspaceFile fileInfo(UUID sessionId, String path) throws SandboxException;

    /**
     * Does not close the stream.
     *
     * @return how many bytes were written
     * @throws SandboxException also when writing to the stream failed
     */
    long readFile(UUID sessionId, String path, OutputStream target) throws SandboxException;

    /**
     * Creates the file's folders and replaces a file already there. Either the whole file is
     * written or nothing changes.
     *
     * @return the size of the file
     * @throws InvalidWorkspacePathException also when something that is not a file is in the way
     * @throws FileTooLargeException if the stream holds more than maxBytes, or the file does not
     *     fit in the space left in /workspace
     */
    long writeFile(UUID sessionId, String path, InputStream content, long maxBytes) throws SandboxException;

    boolean isRunning(UUID sessionId);

    /** Also stops any exec still running. Does nothing if there is nothing to remove. */
    void destroy(UUID sessionId);

    /**
     * For a worker starting up after a crash: all its session containers and folders are leftovers.
     *
     * @return the ids of the sessions whose containers were removed
     */
    Set<UUID> removeLeftovers(String workerId);
}
