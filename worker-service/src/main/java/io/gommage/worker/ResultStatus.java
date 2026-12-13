package io.gommage.worker;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.sandbox.SandboxResult;

/** Shared by jobs and execs, so an exec reads the same as a job that ran the same code. */
public record ResultStatus(JobStatus status, FailureReason failureReason) {

    /** @throws IllegalArgumentException for CANCELLED, whose status the cancel has already written */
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
