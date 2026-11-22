package io.gommage.api.worker;

import static org.assertj.core.api.Assertions.assertThat;

import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.common.messaging.JobOutputMessage;
import io.gommage.common.messaging.Topics;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import io.gommage.jobstore.WorkerRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * The API's check for workers that fell silent, against a real PostgreSQL and a real Kafka. Its
 * schedule is set to an hour, so it never runs by itself here: each test sets up workers and jobs
 * the way they would be, runs the check once and looks at what changed.
 *
 * <p>The check sends an END only after the broker has stored it, so once it has returned, every
 * END it sent can be read from the topic.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "gommage.workers.lost-check-every=1h")
class LostWorkerCheckTests {

    private static final String URL = "http://localhost:8081";

    @Autowired
    private LostWorkerCheck check;

    @Autowired
    private JobRepository jobs;

    @Autowired
    private WorkerRepository workers;

    @Autowired
    private SessionRepository sessions;

    @Autowired
    private JsonMapper json;

    @Autowired
    private KafkaConnectionDetails kafka;

    private final Instant aMinuteAgo = Instant.now().minusSeconds(60);

    @BeforeEach
    void startEmpty() {
        jobs.deleteAll();
        sessions.deleteAll();
        workers.deleteAll();
    }

    @Test
    void aRunningJobOfAWorkerThatFellSilentFailsAsWorkerLost() {
        workers.register("silent", URL, 4, aMinuteAgo);
        UUID id = runningJob("silent", aMinuteAgo);

        check.run();

        Job job = jobs.findById(id).orElseThrow();
        assertThat(job.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(job.getFailureReason()).isEqualTo(FailureReason.WORKER_LOST);
        assertThat(job.getFinishedAt()).isNotNull();
        assertThat(endsSentFor(id)).isEqualTo(1);

        // A second run, here or on another API instance, finds nothing left to do.
        check.run();
        assertThat(endsSentFor(id)).isEqualTo(1);
    }

    @Test
    void aRunningJobOfAWorkerWithNoRowFailsToo() {
        UUID id = runningJob("unknown", aMinuteAgo);

        check.run();

        assertThat(jobs.findById(id).orElseThrow().getFailureReason()).isEqualTo(FailureReason.WORKER_LOST);
        assertThat(endsSentFor(id)).isEqualTo(1);
    }

    @Test
    void aRunningJobOfALiveWorkerIsLeftAlone() {
        workers.register("live", URL, 4, Instant.now());
        UUID id = runningJob("live", aMinuteAgo);

        check.run();

        assertThat(jobs.findById(id).orElseThrow().getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(endsSentFor(id)).isZero();
    }

    @Test
    void aJobClaimedJustNowIsLeftAloneEvenIfItsWorkerHasNoRowYet() {
        // The worker's first write failed. It writes its row at its next heartbeat.
        UUID id = runningJob("starting", Instant.now());

        check.run();

        assertThat(jobs.findById(id).orElseThrow().getStatus()).isEqualTo(JobStatus.RUNNING);
        assertThat(endsSentFor(id)).isZero();
    }

    @Test
    void queuedAndEndedJobsAreLeftAlone() {
        workers.register("silent", URL, 4, aMinuteAgo);
        UUID queued = jobs.save(python()).getId();
        UUID succeeded = runningJob("silent", aMinuteAgo);
        assertThat(jobs.finish(succeeded, "silent", JobStatus.SUCCEEDED, null, 0, "hello\n", "", false, 12L, aMinuteAgo))
                .isEqualTo(1);
        UUID cancelled = runningJob("silent", aMinuteAgo);
        assertThat(jobs.cancel(cancelled, aMinuteAgo)).isEqualTo(1);

        check.run();

        assertThat(jobs.findById(queued).orElseThrow().getStatus()).isEqualTo(JobStatus.QUEUED);
        assertThat(jobs.findById(succeeded).orElseThrow().getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(jobs.findById(cancelled).orElseThrow().getStatus()).isEqualTo(JobStatus.CANCELLED);
        assertThat(List.of(queued, succeeded, cancelled)).allSatisfy(id -> assertThat(endsSentFor(id)).isZero());
    }

    @Test
    void aResultThatComesAfterTheCheckIsDropped() {
        workers.register("slow", URL, 4, aMinuteAgo);
        UUID id = runningJob("slow", aMinuteAgo);

        check.run();
        // The worker was only slow. It comes back and writes the result of the job it ran.
        int written = jobs.finish(id, "slow", JobStatus.SUCCEEDED, null, 0, "hello\n", "", false, 12L, Instant.now());

        assertThat(written).isZero();
        assertThat(jobs.findById(id).orElseThrow().getFailureReason()).isEqualTo(FailureReason.WORKER_LOST);
    }

    @Test
    void theSessionsOfASilentWorkerEndInTheSameRun() {
        workers.register("silent", URL, 4, aMinuteAgo);
        UUID session = sessions.save(new Session("python", 500, 512, 600, 3600, "silent")).getId();
        UUID job = runningJob("silent", aMinuteAgo);

        check.run();

        Session row = sessions.findById(session).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SessionStatus.ENDED);
        assertThat(row.getEndReason()).isEqualTo(SessionEndReason.WORKER_LOST);
        assertThat(jobs.findById(job).orElseThrow().getStatus()).isEqualTo(JobStatus.FAILED);
    }

    // ---- helpers ----------------------------------------------------------------------------

    private static Job python() {
        return new Job("python", "print('hello')", null, 500, 256, 10);
    }

    /** A job in the state a worker leaves it in while it runs the job, claimed at the given moment. */
    private UUID runningJob(String workerId, Instant claimedAt) {
        UUID id = jobs.save(python()).getId();
        assertThat(jobs.claim(id, workerId, claimedAt)).isEqualTo(1);
        return id;
    }

    /** Reads the output topic from the start and counts the END messages for the job. */
    private long endsSentFor(UUID jobId) {
        Map<String, Object> settings = Map.of(
                "bootstrap.servers", String.join(",", kafka.getBootstrapServers()),
                "key.deserializer", StringDeserializer.class,
                "value.deserializer", StringDeserializer.class);
        long ends = 0;
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(settings)) {
            List<TopicPartition> partitions = consumer.partitionsFor(Topics.JOB_OUTPUT).stream()
                    .map(info -> new TopicPartition(Topics.JOB_OUTPUT, info.partition()))
                    .toList();
            Map<TopicPartition, Long> endOffsets = consumer.endOffsets(partitions);
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < endOffsets.get(partition))) {
                for (ConsumerRecord<String, String> message : consumer.poll(Duration.ofMillis(200))) {
                    if (jobId.toString().equals(message.key())
                            && json.readValue(message.value(), JobOutputMessage.class).kind() == JobOutputMessage.Kind.END) {
                        ends++;
                    }
                }
            }
        }
        return ends;
    }
}
