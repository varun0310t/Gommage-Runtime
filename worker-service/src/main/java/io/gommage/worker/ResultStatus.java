package io.gommage.worker;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.sandbox.SandboxResult;

/**
 * What a sandbox result counts as: a final status and, for FAILED, why. Jobs and session execs
 * share this rule, so an exec reads the same as a job that ran the same code.
 *
 * @param failureReason why it FAILED. Null for any other status.
 */
public record ResultStatus(JobStatus status, FailureReason failureReason) {

    /**
     * Exit 0 is SUCCEEDED, any other exit code is FAILED with NON_ZERO_EXIT. Killed for memory is
     * FAILED with OOM_KILLED, and killed at the time limit is TIMED_OUT.
     *
     * @throws IllegalArgumentException for CANCELLED, whose status the cancel request has already
     *     written
     */
    public static ResultStatus of(SandboxResult result) {
        return switch (result.outcome()) {
            case EXITED -> result.exitCode() == 0
                    ? new ResultStatus(JobStatus.SUCCEEDED, null)
                    : new ResultStatus(JobStatus.FAILED, FailureReason.NON_ZERO_EXIT);
            case OOM_KILLED -> new ResultStatus(JobStatus.FAILED, FailureReason.OOM_KILLED);
            case TIMED_OUT -> new ResultStatus(JobStatus.TIMED_OUT, null);
            case CANCELLED -> throw new IllegalArgumentException("A cancelled run has no status of its own here");
        };
    }
}
