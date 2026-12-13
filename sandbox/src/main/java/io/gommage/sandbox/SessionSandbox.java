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
 * Runs sessions: sandboxes that stay alive between commands, so the files one exec writes are
 * there for the next. Each exec is a new process; only files carry over.
 *
 * <p>This only deals with the containers. Deciding when a session ends, and making execs to one
 * session wait for each other, is up to the caller. Execs to one session that overlap do run side
 * by side.
 */
public interface SessionSandbox {

    /**
     * Starts a session's container and returns once it is running.
     *
     * @return the id of the container
     * @throws SandboxException if the container could not be started. Nothing is left behind then.
     */
    String start(SessionSpec spec) throws SandboxException;

    /** Runs one exec in a session and waits for it to end, like {@link SandboxRunner#run}. */
    default SandboxResult exec(UUID sessionId, ExecSpec spec) throws SandboxException {
        return exec(sessionId, spec, OutputListener.NONE);
    }

    /**
     * Runs one exec in a session and waits for it to end. The outcome is never CANCELLED.
     * Processes the exec started in the background keep running after it has ended.
     *
     * @throws SessionGoneException if the session's container is not running any more
     * @throws SandboxException if this sandbox is not running the session, the exec kind is
     *     unknown, or the sandbox itself failed
     */
    SandboxResult exec(UUID sessionId, ExecSpec spec, OutputListener listener) throws SandboxException;

    /**
     * The entries in the session's /workspace, at most {@link WorkspaceListing#MAX_ENTRIES}.
     *
     * @throws SessionGoneException if the session's container is not running any more
     * @throws SandboxException if this sandbox is not running the session, or the sandbox itself failed
     */
    WorkspaceListing listFiles(UUID sessionId) throws SandboxException;

    /**
     * The file at the path in the session's /workspace. A link is followed to what it points to,
     * as reading the path would.
     *
     * @param path relative to /workspace, under the rules of {@link WorkspacePaths}
     * @throws InvalidWorkspacePathException if the path breaks those rules
     * @throws WorkspaceFileNotFoundException if nothing is there, or what is there is not a file
     * @throws SessionGoneException if the session's container is not running any more
     * @throws SandboxException if this sandbox is not running the session, or the sandbox itself failed
     */
    WorkspaceFile fileInfo(UUID sessionId, String path) throws SandboxException;

    /**
     * Writes the content of the file at the path to the stream, byte for byte, and returns once
     * all of it is written. Does not close the stream.
     *
     * @return how many bytes were written
     * @throws InvalidWorkspacePathException if the path breaks the rules of {@link WorkspacePaths}
     * @throws WorkspaceFileNotFoundException if there is no file to read there
     * @throws SessionGoneException if the session's container is not running any more
     * @throws SandboxException if writing to the stream failed, or the sandbox itself failed
     */
    long readFile(UUID sessionId, String path, OutputStream target) throws SandboxException;

    /**
     * Writes the stream to the file at the path, creating its folders and replacing a file that is
     * already there. Either the whole file is written or nothing changes.
     *
     * @param maxBytes the most the stream may hold
     * @return the size of the file
     * @throws InvalidWorkspacePathException if the path breaks the rules of {@link WorkspacePaths},
     *     or names something that cannot be replaced by a file, such as a folder
     * @throws FileTooLargeException if the stream holds more than maxBytes, or the file does not
     *     fit in the space left in /workspace
     * @throws SessionGoneException if the session's container is not running any more
     * @throws SandboxException if this sandbox is not running the session, or the sandbox itself failed
     */
    long writeFile(UUID sessionId, String path, InputStream content, long maxBytes) throws SandboxException;

    /** Whether the session's container is still running. */
    boolean isRunning(UUID sessionId);

    /**
     * Stops the session and removes its container and files, including any exec still running in
     * it. Does nothing if there is nothing to remove.
     */
    void destroy(UUID sessionId);

    /**
     * Removes every session container the given worker left behind, running or not, and all of
     * that worker's session files, also those of sessions whose containers are gone already. For
     * a worker starting up after it was stopped without warning.
     *
     * @return the ids of the sessions whose containers were removed
     * @throws IllegalArgumentException if the worker id breaks {@link WorkerIds#RULE}
     */
    Set<UUID> removeLeftovers(String workerId);
}
