package io.gommage.common.messaging;

import java.util.UUID;

/**
 * One message about a job's output, sent by the worker running the job while it runs.
 *
 * @param seq counts the output pieces of one job: 1, 2, 3 and so on. Lets a reader notice a
 *     piece it has already seen. 0 for END.
 * @param data the text of the piece. Null for END.
 */
public record JobOutputMessage(UUID jobId, long seq, Kind kind, String data) {

    public enum Kind {
        /** A piece of what the job wrote to stdout. */
        STDOUT,
        /** A piece of what the job wrote to stderr. */
        STDERR,
        /**
         * Nothing more will come for this job. Sent after the job's final status is in the
         * database, so whoever reads this can look the status up there.
         */
        END
    }

    public static JobOutputMessage end(UUID jobId) {
        return new JobOutputMessage(jobId, 0, Kind.END, null);
    }
}
