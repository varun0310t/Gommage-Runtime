package io.gommage.sandbox;

import java.util.regex.Pattern;

/**
 * Every container a worker starts carries its id as a label, and its files sit in folders named
 * after it. So a worker that starts again after a crash can remove everything it left behind,
 * whatever the database says.
 */
public final class WorkerIds {

    public static final String LABEL = "gommage.worker-id";

    public static final String RULE = "A worker id is letters, digits, '.', '_' and '-', starts with a"
            + " letter or digit, and is at most 64 characters long.";

    /** A plain file name, since it names a folder on the host, and no longer than its database columns. */
    private static final Pattern PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    private WorkerIds() {
    }

    public static boolean isValid(String workerId) {
        return workerId != null && PATTERN.matcher(workerId).matches();
    }

    /** For use right before the id goes into a path on the host. */
    static String checked(String workerId) {
        if (!isValid(workerId)) {
            throw new IllegalArgumentException("Not a valid worker id: " + workerId + ". " + RULE);
        }
        return workerId;
    }
}
