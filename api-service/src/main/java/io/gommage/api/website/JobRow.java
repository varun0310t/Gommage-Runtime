package io.gommage.api.website;

import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.ListedJob;
import java.time.Instant;
import java.util.UUID;

/**
 * A job in the list.
 *
 * @param label a line of its code to know it by
 * @param createdBy the name of the key it was submitted with. Null for one from before there were keys
 * @param durationMs null if it is not over, or never ran
 */
record JobRow(
        UUID id,
        String label,
        JobStatus status,
        FailureReason failureReason,
        Integer exitCode,
        String createdBy,
        Instant createdAt,
        Long durationMs) {

    private static final int LABEL_LENGTH = 200;

    static JobRow of(ListedJob job) {
        return new JobRow(
                job.getId(),
                label(job.getCode()),
                job.getStatus(),
                job.getFailureReason(),
                job.getExitCode(),
                job.getCreatedBy(),
                job.getCreatedAt(),
                job.getDurationMs());
    }

    /** Programs begin with their imports, which look alike, so the first line after them says more. */
    static String label(String code) {
        String line = code.lines()
                .map(String::strip)
                .filter(text -> !text.isEmpty() && !text.startsWith("import ") && !text.startsWith("from "))
                .findFirst()
                .orElseGet(() -> code.strip().lines().findFirst().orElse(""));
        return line.length() <= LABEL_LENGTH ? line : line.substring(0, LABEL_LENGTH);
    }
}
