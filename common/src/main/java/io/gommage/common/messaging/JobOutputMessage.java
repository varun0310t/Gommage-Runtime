package io.gommage.common.messaging;

import java.util.UUID;

/**
 * @param seq 1, 2, 3 and so on for one job's pieces, so a reader can skip a piece it has already
 *     seen. 0 for END.
 * @param data null for END
 */
public record JobOutputMessage(UUID jobId, long seq, Kind kind, String data) {

    public enum Kind {
        STDOUT,
        STDERR,
        /** Sent once the job's final status is in the database, so a reader can look it up there. */
        END
    }

    public static JobOutputMessage end(UUID jobId) {
        return new JobOutputMessage(jobId, 0, Kind.END, null);
    }
}
