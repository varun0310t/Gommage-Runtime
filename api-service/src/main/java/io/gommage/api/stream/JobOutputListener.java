package io.gommage.api.stream;

import io.gommage.common.messaging.JobOutputMessage;
import io.gommage.common.messaging.Topics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the output topic and hands every message to {@link JobStreams}.
 *
 * <p>A client watching a job can be connected to any API instance, so every instance has to see
 * every message. That is why each one reads the topic as a consumer group of its own. With a
 * shared group Kafka would give each message to one instance only.
 */
@Component
class JobOutputListener {

    private static final Logger log = LoggerFactory.getLogger(JobOutputListener.class);

    private final JobStreams streams;
    private final JsonMapper json;

    JobOutputListener(JobStreams streams, JsonMapper json) {
        this.streams = streams;
        this.json = json;
    }

    /**
     * auto.offset.reset=latest: an instance that has just started reads from now on. Output from
     * before it existed belongs to jobs nobody can be watching through it.
     */
    @KafkaListener(
            topics = Topics.JOB_OUTPUT,
            groupId = "sandbox-output-#{@apiInstanceId}",
            properties = {"auto.offset.reset=latest"})
    void onOutput(String message) {
        JobOutputMessage output;
        try {
            output = json.readValue(message, JobOutputMessage.class);
        } catch (JacksonException e) {
            log.error("Skipping a message on {} that is not an output message: {}", Topics.JOB_OUTPUT, message, e);
            return;
        }
        if (output.jobId() == null || output.kind() == null) {
            return;
        }
        if (output.kind() == JobOutputMessage.Kind.END) {
            streams.end(output.jobId());
        } else if (output.data() != null) {
            streams.add(output);
        }
    }
}
