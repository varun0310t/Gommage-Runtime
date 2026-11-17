package io.gommage.common.job;

/**
 * The states of a job. QUEUED and RUNNING are live states; the other four are final and never
 * change once written.
 */
public enum JobStatus {
    QUEUED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    TIMED_OUT,
    CANCELLED;

    /** Whether the job has ended, however it ended. */
    public boolean isFinal() {
        return this != QUEUED && this != RUNNING;
    }
}
