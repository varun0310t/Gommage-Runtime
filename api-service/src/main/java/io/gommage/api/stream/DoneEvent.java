package io.gommage.api.stream;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;

/** The data of the done event, the last one on a stream: how the job ended. */
record DoneEvent(
        JobStatus status, FailureReason failureReason, Integer exitCode, Long durationMs, boolean outputTruncated) {

    static DoneEvent from(Job job) {
        return new DoneEvent(
                job.getStatus(), job.getFailureReason(), job.getExitCode(), job.getDurationMs(), job.isOutputTruncated());
    }
}
