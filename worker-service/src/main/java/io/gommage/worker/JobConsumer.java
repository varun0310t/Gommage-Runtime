package io.gommage.worker;

import io.gommage.common.messaging.JobMessage;
import io.gommage.common.messaging.Topics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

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
     * The message is only marked done once the job has a final status, so a job is never lost if
     * the worker dies. Kafka delivers it again, and the claim decides whether it still needs running.
     *
     * <ul>
     *   <li>max.poll.records=1: a thread never holds jobs it is not running yet.
     *   <li>max.poll.interval.ms=120000: longer than the longest job, 60 seconds, or Kafka would
     *       count the consumer as gone.
     *   <li>session.timeout.ms=15000: how long a dead worker's partitions wait before they move.
     *       The default 45 s is long for a job; much lower, and a worker slow for a moment is
     *       thrown out.
     *   <li>auto.offset.reset=earliest: the first worker ever also gets the jobs sent before it.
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
