package io.gommage.api.session;

import io.gommage.common.session.SessionEndReason;

/**
 * A call to a worker's internal port that did not succeed: the worker answered with an error, or
 * it could not be reached or did not answer in time. {@link SessionService} decides what that
 * means for the client. The cause can name hosts and ports, so it is for the log only.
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

    /** The HTTP status the worker answered with, or 0 when it gave no answer at all. */
    public int status() {
        return status;
    }

    /** The detail of the worker's problem answer. Null if it had none. */
    public String detail() {
        return detail;
    }

    /** For a 409 because the session has ended: the reason the worker gave. Null otherwise. */
    public SessionEndReason endReason() {
        return endReason;
    }

    /** For a 404 because there is no such file: the file's path. Null for a session not held there. */
    public String path() {
        return path;
    }
}
