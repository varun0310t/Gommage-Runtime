package io.gommage.sandbox;

import java.util.regex.Pattern;

/**
 * How a worker's id marks what it leaves on its machine. Every container a worker starts, for a
 * job or a session, carries the id as a label, and its files sit in folders named after it. So a
 * worker that starts again after a crash can find and remove everything it left behind, whatever
 * the database says about its jobs and sessions.
 */
public final class WorkerIds {

    /** Label on every job and session container, holding the id of the worker that started it. */
    public static final String LABEL = "gommage.worker-id";

    /** What a worker id may look like, in words. */
    public static final String RULE = "A worker id is letters, digits, '.', '_' and '-', starts with a"
            + " letter or digit, and is at most 64 characters long.";

    /**
     * A plain file name, since it names a folder on the host: no slashes, and never "." or "..".
     * No longer than the database columns that hold it.
     */
    private static final Pattern PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    private WorkerIds() {
    }

    /** Whether the id follows {@link #RULE}. */
    public static boolean isValid(String workerId) {
        return workerId != null && PATTERN.matcher(workerId).matches();
    }

    /**
     * Returns the id once it is known to follow {@link #RULE}. For use right before the id goes
     * into a path on the host.
     *
     * @throws IllegalArgumentException if it does not
     */
    static String checked(String workerId) {
        if (!isValid(workerId)) {
            throw new IllegalArgumentException("Not a valid worker id: " + workerId + ". " + RULE);
        }
        return workerId;
    }
}
