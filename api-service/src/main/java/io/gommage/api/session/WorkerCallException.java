package io.gommage.api.session;

import io.gommage.common.session.SessionEndReason;

/**
 * An error answer, or no answer in time. The cause can name hosts and ports, so it is for the log
 * only.
 */
public class WorkerCallException extends RuntimeException {

    private final int status;
    private final String detail;
    private final SessionEndReason endReason;
    private final String path;

    WorkerCallException(int status, String detail, SessionEndReason endReason, String path, Throwable cause) {
        super(status == 0 ? "The worker did not answer" : "The worker answered " + status, cause);
        this.status = status;
        this.detail = detail;
        this.endReason = endReason;
        this.path = path;
    }

    /** 0 when the worker gave no answer at all. */
    public int status() {
        return status;
    }

    /** Null if the answer had none. */
    public String detail() {
        return detail;
    }

    /** Only for a 409 because the session has ended. */
    public SessionEndReason endReason() {
        return endReason;
    }

    /** Only for a 404 because there is no such file. Null for a session not held there. */
    public String path() {
        return path;
    }
}
