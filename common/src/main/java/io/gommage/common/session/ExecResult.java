package io.gommage.common.session;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;

/**
 * SUCCEEDED; FAILED with NON_ZERO_EXIT, OOM_KILLED or SANDBOX_ERROR; or TIMED_OUT.
 *
 * @param failureReason null unless FAILED
 * @param exitCode 137 when killed; null when the sandbox failed and the code never ran
 */
public record ExecResult(
        JobStatus status,
        FailureReason failureReason,
        Integer exitCode,
        String stdout,
        String stderr,
        boolean outputTruncated,
        long durationMs) {
}
