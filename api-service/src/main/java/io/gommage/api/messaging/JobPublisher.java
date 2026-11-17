package io.gommage.api.messaging;

import io.gommage.common.messaging.JobControlMessage;
import io.gommage.common.messaging.JobMessage;
import io.gommage.common.messaging.JobOutputMessage;
import io.gommage.common.messaging.Topics;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends messages about jobs to the workers and to the other API instances. Each call waits until the broker has stored the
 * message, so when it returns the message cannot be lost any more.
 */
@Component
public class JobPublisher {

    private static final int SEND_TIMEOUT_SECONDS = 10;

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;

    public JobPublisher(KafkaTemplate<String, String> kafka, JsonMapper json) {
        this.kafka = kafka;
        this.json = json;
    }

    /**
     * Puts a job in line to be run by a worker.
     *
     * @throws QueueUnavailableException if the message could not be stored
     */
    public void publishJob(UUID jobId) {
        send(Topics.JOBS, jobId, new JobMessage(jobId));
    }

    /**
     * Tells every worker to stop the job if it is running it.
     *
     * @throws QueueUnavailableException if the message could not be stored
     */
    public void publishCancel(UUID jobId) {
        send(Topics.JOB_CONTROL, jobId, new JobControlMessage(jobId, JobControlMessage.Action.CANCEL));
    }

    /**
     * Tells every API instance that the job has ended, so they close the streams of clients
     * watching it. For a job the API ended itself; a worker announces the end of a job it ran.
     *
     * @throws QueueUnavailableException if the message could not be stored
     */
    public void publishEnd(UUID jobId) {
        send(Topics.JOB_OUTPUT, jobId, JobOutputMessage.end(jobId));
    }

    /** The job id is the key, so all messages about one job stay in order on one partition. */
    private void send(String topic, UUID jobId, Object message) {
        try {
            kafka.send(topic, jobId.toString(), json.writeValueAsString(message))
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new QueueUnavailableException("Interrupted while sending to " + topic, e);
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            throw new QueueUnavailableException("Could not send to " + topic, e);
        }
    }
}
