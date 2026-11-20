package io.gommage.common.session;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;

/**
 * How one exec in a session ended. Uses the same values as a job: SUCCEEDED; FAILED with
 * NON_ZERO_EXIT, OOM_KILLED or SANDBOX_ERROR; or TIMED_OUT.
 *
 * @param failureReason why it FAILED. Null otherwise.
 * @param exitCode the exit code of the exec's process, 137 when it was killed. Null when the
 *     sandbox failed and the code never ran.
 * @param outputTruncated true when stdout or stderr was longer than the output limit and was cut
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
