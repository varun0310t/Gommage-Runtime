package io.gommage.worker;

import io.gommage.common.messaging.JobControlMessage;
import io.gommage.common.messaging.Topics;
import io.gommage.sandbox.SandboxRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the control topic and stops a job's container when the job is cancelled.
 *
 * <p>The API cannot know which worker runs a job, so every worker has to see every message. That
 * is why each worker reads this topic as a consumer group of its own, named after its id. With a
 * shared group Kafka would give each message to one worker only.
 */
@Component
public class ControlListener {

    private static final Logger log = LoggerFactory.getLogger(ControlListener.class);

    private final SandboxRunner sandbox;
    private final JsonMapper json;

    public ControlListener(SandboxRunner sandbox, JsonMapper json) {
        this.sandbox = sandbox;
        this.json = json;
    }

    /**
     * auto.offset.reset=latest: a worker starting for the first time has no use for cancels that
     * were sent before it existed.
     */
    @KafkaListener(
            topics = Topics.JOB_CONTROL,
            groupId = "sandbox-control-#{@workerId}",
            properties = {"auto.offset.reset=latest"})
    public void onControl(String message) {
        JobControlMessage control;
        try {
            control = json.readValue(message, JobControlMessage.class);
        } catch (JacksonException e) {
            log.error("Skipping a message on {} that is not a control message: {}", Topics.JOB_CONTROL, message, e);
            return;
        }
        if (control.jobId() == null || control.action() != JobControlMessage.Action.CANCEL) {
            return;
        }
        // False for every worker but the one running the job, and for all of them if the job
        // was still QUEUED: then the claim keeps it from ever starting.
        if (sandbox.kill(control.jobId())) {
            log.info("Stopping job {} because it was cancelled", control.jobId());
        }
    }
}
