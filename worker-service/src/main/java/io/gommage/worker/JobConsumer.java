package io.gommage.worker;

import io.gommage.common.messaging.JobMessage;
import io.gommage.common.messaging.Topics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the jobs topic and runs each job. All workers share one consumer group, so Kafka gives
 * each job to one of them.
 */
@Component
public class JobConsumer {

    private static final Logger log = LoggerFactory.getLogger(JobConsumer.class);

    private final JobExecution execution;
    private final JsonMapper json;

    public JobConsumer(JobExecution execution, JsonMapper json) {
        this.execution = execution;
        this.json = json;
    }

    /**
     * Runs the job and returns when it has reached a final status. Only then is the message
     * marked as done, so a job is never lost if the worker dies in the middle; Kafka delivers it
     * again and the claim in {@link JobExecution} decides whether it still needs running.
     *
     * <p>The consumer settings follow from that:
     *
     * <ul>
     *   <li>max.poll.records=1: a thread takes one job at a time, so it never holds jobs it is not
     *       running yet.
     *   <li>max.poll.interval.ms=120000: Kafka removes a consumer that does not come back for
     *       more within this time. It has to be longer than the longest job, which is 60 seconds.
     *   <li>session.timeout.ms=15000: how long Kafka waits for a silent worker before it gives
     *       that worker's partitions to the others. Jobs in those partitions wait that long after
     *       a crash. The default of 45 seconds is a long wait for a job; much lower and a worker
     *       that is only slow for a moment would be thrown out.
     *   <li>auto.offset.reset=earliest: the first worker ever to start also gets the jobs that
     *       were submitted before it.
     * </ul>
     */
    @KafkaListener(
            topics = Topics.JOBS,
            groupId = Topics.WORKERS_GROUP,
            concurrency = "${gommage.worker.concurrency}",
            properties = {
                "max.poll.records=1",
                "max.poll.interval.ms=120000",
                "session.timeout.ms=15000",
                "auto.offset.reset=earliest"
            })
    public void onJob(String message) {
        JobMessage job;
        try {
            job = json.readValue(message, JobMessage.class);
        } catch (JacksonException e) {
            // Retrying cannot fix a message that is not valid, so it is logged and passed over.
            log.error("Skipping a message on {} that is not a job: {}", Topics.JOBS, message, e);
            return;
        }
        if (job.jobId() == null) {
            log.error("Skipping a message on {} that has no job id: {}", Topics.JOBS, message);
            return;
        }
        execution.run(job.jobId());
    }
}
