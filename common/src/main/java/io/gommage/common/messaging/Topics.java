package io.gommage.common.messaging;

/** Every message is keyed by its job id. */
public final class Topics {

    /** Read by the workers as one consumer group, so each job goes to one worker. */
    public static final String JOBS = "sandbox.jobs";

    /** The most jobs running at once across all workers: a partition's consumer runs one at a time. */
    public static final int JOBS_PARTITIONS = 6;

    /** Read by every worker, because the sender cannot know which one has the job. */
    public static final String JOB_CONTROL = "sandbox.job-control";

    /** Read by every API instance, because a client watching a job may be connected to any of them. */
    public static final String JOB_OUTPUT = "sandbox.job-output";

    public static final int JOB_OUTPUT_PARTITIONS = 6;

    /** One hour: output messages are only for watching live. The database has the full output. */
    public static final String JOB_OUTPUT_RETENTION_MS = "3600000";

    public static final String WORKERS_GROUP = "sandbox-workers";

    private Topics() {
    }
}
