package io.gommage.common.messaging;

/** The Kafka topics the services talk over. Every message is keyed by job id. */
public final class Topics {

    /**
     * Jobs waiting to run. The API writes a {@link JobMessage} for each accepted job; the workers
     * read it as one consumer group, so each job goes to one worker.
     */
    public static final String JOBS = "sandbox.jobs";

    /**
     * How many jobs can be handed out at the same time, across all workers. A partition is read
     * by one consumer thread, which runs one job at a time.
     */
    public static final int JOBS_PARTITIONS = 6;

    /**
     * Signals about jobs, such as cancel. The API writes a {@link JobControlMessage}; every
     * worker reads every message, because the sender cannot know which worker has the job.
     */
    public static final String JOB_CONTROL = "sandbox.job-control";

    /**
     * The output of running jobs, piece by piece, as {@link JobOutputMessage}s. The worker running
     * a job writes them; every API instance reads every message, because a client watching the
     * job may be connected to any of them.
     */
    public static final String JOB_OUTPUT = "sandbox.job-output";

    public static final int JOB_OUTPUT_PARTITIONS = 6;

    /**
     * How long Kafka keeps output messages, in milliseconds: one hour. They are only for
     * watching a job live. The full output is in the database once the job has ended.
     */
    public static final String JOB_OUTPUT_RETENTION_MS = "3600000";

    /** The consumer group all workers share for {@link #JOBS}. */
    public static final String WORKERS_GROUP = "sandbox-workers";

    private Topics() {
    }
}
