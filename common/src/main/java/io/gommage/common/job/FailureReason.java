package io.gommage.common.job;

/** Why a job ended as FAILED. */
public enum FailureReason {
    /** The code ran and exited with a non-zero exit code. */
    NON_ZERO_EXIT,
    /** The job used more memory than its limit and the kernel killed it. */
    OOM_KILLED,
    /** The sandbox itself failed, for example the container could not be created. */
    SANDBOX_ERROR,
    /** The process running the job stopped before the job finished. */
    WORKER_LOST
}
