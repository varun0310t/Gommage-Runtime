package io.gommage.sandbox;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Everything the sandbox needs to start a session.
 *
 * @param workerId the worker that holds the session. Put on the container as a label, and names
 *     the worker's folder on the host, so a worker can find what it left behind after a crash.
 *     Must follow {@link #WORKER_ID_RULE}.
 * @param environment the name of an environment under gommage.sandbox.sessions.environments
 * @param cpuMillicores CPU limit for the whole session, in thousandths of one core
 * @param memoryMb memory limit for the whole session, including what /workspace holds
 * @param lifetimeSec after this many seconds the container stops and removes itself, whatever
 *     else happens. A backstop: the caller normally ends the session earlier.
 */
public record SessionSpec(
        UUID sessionId, String workerId, String environment, int cpuMillicores, int memoryMb, int lifetimeSec) {

    /** What a worker id may look like, in words. */
    public static final String WORKER_ID_RULE = "A worker id is letters, digits, '.', '_' and '-', starts with a"
            + " letter or digit, and is at most 64 characters long.";

    /**
     * A plain file name, since it names a folder on the host: no slashes, and never "." or "..".
     * No longer than the database columns that hold it.
     */
    private static final Pattern WORKER_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    /** Whether the id follows {@link #WORKER_ID_RULE}. */
    public static boolean isValidWorkerId(String workerId) {
        return workerId != null && WORKER_ID.matcher(workerId).matches();
    }
}
