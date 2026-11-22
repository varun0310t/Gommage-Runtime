package io.gommage.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.common.messaging.JobControlMessage;
import io.gommage.common.messaging.JobMessage;
import io.gommage.common.messaging.JobOutputMessage;
import io.gommage.common.messaging.JobOutputMessage.Kind;
import io.gommage.common.messaging.Topics;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import io.gommage.sandbox.DockerSandboxRunner;
import io.gommage.sandbox.WorkerIds;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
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
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the whole worker against a real PostgreSQL, a real Kafka and real job containers. Each
 * test plays the part of the API: it stores a job and puts its id on the jobs topic. Needs a
 * running Docker daemon and the sandbox-python image, which the Gradle test task builds first.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WorkerTests {

    private static final String WORKER_ID = "test-worker";
    private static final Duration PATIENCE = Duration.ofSeconds(30);

    /** Inside the project folder: Docker Desktop only mounts folders under the home directory. */
    private static final Path JOBS_DIR = Path.of("build", "test-jobs").toAbsolutePath();

    @Autowired
    private JobRepository jobs;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private JsonMapper json;

    @Autowired
    private DockerClient docker;

    @Autowired
    private WorkerRecovery recovery;

    @Autowired
    private KafkaConnectionDetails kafkaConnection;

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("gommage.worker.id", () -> WORKER_ID);
        registry.add("gommage.sandbox.jobs-dir", JOBS_DIR::toString);
        // A language whose image does not exist, to see what a broken sandbox does to a job.
        registry.add("gommage.sandbox.languages.broken.image", () -> "gommage-no-such-image");
        registry.add("gommage.sandbox.languages.broken.file", () -> "main.txt");
        registry.add("gommage.sandbox.languages.broken.command", () -> "true");
    }

    @BeforeEach
    void startWithNoJobs() {
        await().atMost(PATIENCE).until(() -> jobs.findUnfinishedIds().isEmpty());
        jobs.deleteAll();
    }

    // ---- running ----------------------------------------------------------------------------

    @Test
    void aJobFromTheTopicRunsInAContainerAndItsResultIsStored() {
        UUID id = submit(python("print('hello')"));

        Job job = awaitFinal(id);

        assertThat(job.getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(job.getFailureReason()).isNull();
        assertThat(job.getExitCode()).isZero();
        assertThat(job.getStdout()).isEqualTo("hello\n");
        assertThat(job.getStderr()).isEmpty();
        assertThat(job.isOutputTruncated()).isFalse();
        assertThat(job.getDurationMs()).isNotNull();
        assertThat(job.getWorkerId()).isEqualTo(WORKER_ID);
        assertThat(job.getAttempt()).isEqualTo(1);
        assertThat(job.getCreatedAt()).isBeforeOrEqualTo(job.getStartedAt());
        assertThat(job.getStartedAt()).isBeforeOrEqualTo(job.getFinishedAt());
    }

    @Test
    void theStatusGoesFromQueuedToRunningToSucceeded() {
        Job saved = jobs.save(python("import time\ntime.sleep(2)\nprint('done')"));
        assertThat(saved.getStatus()).isEqualTo(JobStatus.QUEUED);
        send(saved.getId());

        // While the code sleeps, the job is visibly RUNNING: claimed by this worker, no result yet.
        await().atMost(PATIENCE).until(() -> statusOf(saved.getId()) == JobStatus.RUNNING);
        Job running = jobs.findById(saved.getId()).orElseThrow();
        assertThat(running.getWorkerId()).isEqualTo(WORKER_ID);
        assertThat(running.getStartedAt()).isNotNull();
        assertThat(running.getFinishedAt()).isNull();
        assertThat(running.getStdout()).isNull();

        Job finished = awaitFinal(saved.getId());
        assertThat(finished.getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(finished.getStdout()).isEqualTo("done\n");
    }

    @Test
    void theCodeCanReadTheStdinOfTheJob() {
        UUID id = submit(new Job("python", "print(input().upper())", "hello", 500, 256, 10));

        assertThat(awaitFinal(id).getStdout()).isEqualTo("HELLO\n");
    }

    @Test
    void codeThatExitsWithAnErrorFailsTheJob() {
        UUID id = submit(python("import sys\nprint('oops', file=sys.stderr)\nsys.exit(3)"));

        Job job = awaitFinal(id);

        assertThat(job.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(job.getFailureReason()).isEqualTo(FailureReason.NON_ZERO_EXIT);
        assertThat(job.getExitCode()).isEqualTo(3);
        assertThat(job.getStderr()).isEqualTo("oops\n");
    }

    @Test
    void codeThatRunsPastItsTimeLimitTimesOut() {
        UUID id = submit(new Job("python", "print('started')\nwhile True: pass", null, 500, 256, 1));

        Job job = awaitFinal(id);

        assertThat(job.getStatus()).isEqualTo(JobStatus.TIMED_OUT);
        assertThat(job.getFailureReason()).isNull();
        assertThat(job.getStdout()).isEqualTo("started\n");
    }

    @Test
    void codeThatUsesTooMuchMemoryFailsAsOomKilled() {
        UUID id = submit(new Job("python", "x = b'x' * (200 * 1024 * 1024)", null, 500, 32, 10));

        Job job = awaitFinal(id);

        assertThat(job.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(job.getFailureReason()).as("exit code %s", job.getExitCode()).isEqualTo(FailureReason.OOM_KILLED);
    }

    @Test
    void outputWithANulCharacterIsStillStored() {
        UUID id = submit(python("print('a' + chr(0) + 'b')"));

        Job job = awaitFinal(id);

        assertThat(job.getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(job.getStdout()).isEqualTo("a�b\n");
    }

    @Test
    void aBrokenSandboxFailsTheJobWithoutStoringDetails() {
        UUID id = submit(new Job("broken", "anything", null, 500, 256, 10));

        Job job = awaitFinal(id);

        assertThat(job.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(job.getFailureReason()).isEqualTo(FailureReason.SANDBOX_ERROR);
        assertThat(job.getStdout()).isNull();
        assertThat(job.getStderr()).isNull();
    }

    @Test
    void manyJobsAllFinishWithTheirOwnOutput() {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            ids.add(submit(python("print(" + i + ")")));
        }

        for (int i = 0; i < ids.size(); i++) {
            Job job = awaitFinal(ids.get(i));
            assertThat(job.getStatus()).isEqualTo(JobStatus.SUCCEEDED);
            assertThat(job.getStdout()).isEqualTo(i + "\n");
        }
    }

    // ---- live output ---------------------------------------------------------------------------

    @Test
    void theOutputOfAJobIsOnTheOutputTopicWhileItStillRunsAndAnEndFollows() {
        UUID id = submit(python("""
                import sys, time
                print('one')
                time.sleep(4)
                print('oops', file=sys.stderr)
                print('two')
                """));

        await().atMost(PATIENCE).until(() -> !outputOf(id).isEmpty());
        assertThat(statusOf(id)).as("status when the first output was on the topic").isEqualTo(JobStatus.RUNNING);
        assertThat(outputOf(id).getFirst()).isEqualTo(new JobOutputMessage(id, 1, Kind.STDOUT, "one\n"));

        Job job = awaitFinal(id);
        List<JobOutputMessage> messages = awaitEnd(id);
        List<JobOutputMessage> pieces = messages.subList(0, messages.size() - 1);
        assertThat(pieces).extracting(JobOutputMessage::kind).doesNotContain(Kind.END);
        assertThat(pieces).extracting(JobOutputMessage::seq).isSorted().doesNotHaveDuplicates().startsWith(1L);
        assertThat(textOf(pieces, Kind.STDOUT)).isEqualTo(job.getStdout()).isEqualTo("one\ntwo\n");
        assertThat(textOf(pieces, Kind.STDERR)).isEqualTo(job.getStderr()).isEqualTo("oops\n");
    }

    @Test
    void aJobThatCouldNotBeRunStillGetsAnEnd() {
        UUID id = submit(new Job("broken", "anything", null, 500, 256, 10));

        awaitFinal(id);

        assertThat(awaitEnd(id)).containsExactly(JobOutputMessage.end(id));
    }

    // ---- what the queue can throw at a worker -------------------------------------------------

    @Test
    void aJobDeliveredAgainIsNotRunAgain() {
        UUID id = submit(python("print('once')"));
        Job first = awaitFinal(id);

        // Kafka promises each message at least once, so the same job can arrive twice.
        sendTo(0, id);
        sendTo(0, id);
        runAMarkerJobOn(0);

        Job after = jobs.findById(id).orElseThrow();
        assertThat(after.getAttempt()).isEqualTo(1);
        assertThat(after.getStatus()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(after.getFinishedAt()).isEqualTo(first.getFinishedAt());
    }

    @Test
    void aJobCancelledWhileItWaitedIsNeverStarted() {
        Job job = jobs.save(python("print('should never run')"));
        jobs.cancel(job.getId(), Instant.now());

        sendTo(1, job.getId());
        runAMarkerJobOn(1);

        Job after = jobs.findById(job.getId()).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(JobStatus.CANCELLED);
        assertThat(after.getStartedAt()).isNull();
        assertThat(after.getAttempt()).isZero();
        assertThat(after.getStdout()).isNull();
    }

    @Test
    void messagesThatAreNotJobsAreSkipped() {
        kafka.send(Topics.JOBS, 2, "junk", "this is not json");
        kafka.send(Topics.JOBS, 2, "junk", "{\"jobId\": null}");
        kafka.send(Topics.JOBS, 2, "junk", "{\"jobId\": \"" + UUID.randomUUID() + "\"}");

        // The same thread still runs the job that comes after them.
        runAMarkerJobOn(2);
    }

    // ---- cancelling -------------------------------------------------------------------------

    @Test
    void aCancelSignalStopsTheContainerOfARunningJob() {
        UUID id = submit(new Job("python", "import time\ntime.sleep(50)", null, 500, 256, 60));
        await().atMost(PATIENCE).until(() -> statusOf(id) == JobStatus.RUNNING);
        await().atMost(PATIENCE).until(() -> containersOf(id) == 1);

        // What the API does when a job is cancelled: write the status, then tell the workers.
        jobs.cancel(id, Instant.now());
        kafka.send(
                Topics.JOB_CONTROL,
                id.toString(),
                json.writeValueAsString(new JobControlMessage(id, JobControlMessage.Action.CANCEL)));

        // Gone long before the 50 seconds are up, and its end does not overwrite the status.
        await().atMost(Duration.ofSeconds(15)).until(() -> containersOf(id) == 0);
        Job job = jobs.findById(id).orElseThrow();
        assertThat(job.getStatus()).isEqualTo(JobStatus.CANCELLED);
        assertThat(job.getFailureReason()).isNull();
    }

    // ---- recovery after a crash ---------------------------------------------------------------

    @Test
    void jobsThisWorkerWasRunningWhenItDiedAreFailedAsWorkerLost() {
        // Claimed straight in the database, with no thread running them: what a killed worker
        // leaves behind.
        Job mine = jobs.save(python("print(1)"));
        jobs.claim(mine.getId(), WORKER_ID, Instant.now());
        Job someoneElses = jobs.save(python("print(2)"));
        jobs.claim(someoneElses.getId(), "another-worker", Instant.now());
        Job waiting = jobs.save(python("print(3)"));

        assertThat(recovery.failLostJobs()).isEqualTo(1);

        Job failed = jobs.findById(mine.getId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(JobStatus.FAILED);
        assertThat(failed.getFailureReason()).isEqualTo(FailureReason.WORKER_LOST);
        assertThat(failed.getFinishedAt()).isNotNull();
        // Another worker's job and a job still in line are not this worker's to fail.
        assertThat(statusOf(someoneElses.getId())).isEqualTo(JobStatus.RUNNING);
        assertThat(statusOf(waiting.getId())).isEqualTo(JobStatus.QUEUED);
        // Anyone still watching the failed job is told that it has ended.
        assertThat(awaitEnd(mine.getId())).containsExactly(JobOutputMessage.end(mine.getId()));
        assertThat(outputOf(someoneElses.getId())).isEmpty();

        // Finish them, so the next test does not wait for jobs that nobody runs.
        jobs.failAsLost(someoneElses.getId(), "another-worker", Instant.now());
        jobs.cancel(waiting.getId(), Instant.now());
    }

    @Test
    void leftoversAreRemovedAlsoForAJobWhoseRowHasEnded() throws Exception {
        // A job cancelled just as this worker died: the row says CANCELLED, but its container and
        // its folder are still there. Only this worker's id leads to them.
        Job job = jobs.save(python("import time\ntime.sleep(60)"));
        jobs.claim(job.getId(), WORKER_ID, Instant.now());
        jobs.cancel(job.getId(), Instant.now());
        Path folder = Files.createDirectories(
                JOBS_DIR.resolve("jobs").resolve(WORKER_ID).resolve(job.getId().toString()));
        Files.writeString(folder.resolve("main.py"), job.getCode());
        String container = docker.createContainerCmd("sandbox-python")
                .withCmd("sleep", "60")
                .withLabels(Map.of(DockerSandboxRunner.JOB_ID_LABEL, job.getId().toString(), WorkerIds.LABEL, WORKER_ID))
                .exec()
                .getId();
        docker.startContainerCmd(container).exec();

        assertThat(recovery.failLostJobs()).isZero();

        assertThat(containersOf(job.getId())).isZero();
        assertThat(folder).doesNotExist();
        assertThat(statusOf(job.getId())).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void aFinalStatusIsNeverOverwritten() {
        UUID id = submit(python("print('hello')"));
        awaitFinal(id);

        assertThat(jobs.claim(id, WORKER_ID, Instant.now())).isZero();
        assertThat(jobs.cancel(id, Instant.now())).isZero();
        assertThat(jobs.failAsLost(id, WORKER_ID, Instant.now())).isZero();
        assertThat(jobs.finish(
                        id, WORKER_ID, JobStatus.FAILED, FailureReason.SANDBOX_ERROR, 1, "", "", false, 0L, Instant.now()))
                .isZero();
        assertThat(statusOf(id)).isEqualTo(JobStatus.SUCCEEDED);
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** A Python job with default limits, not saved yet. */
    private static Job python(String code) {
        return new Job("python", code, null, 500, 256, 10);
    }

    /** Stores the job and puts its id on the jobs topic, as the API does. */
    private UUID submit(Job job) {
        UUID id = jobs.save(job).getId();
        send(id);
        return id;
    }

    private void send(UUID jobId) {
        kafka.send(Topics.JOBS, jobId.toString(), json.writeValueAsString(new JobMessage(jobId)));
    }

    /** Sends to one chosen partition, to control what a single consumer thread sees and in what order. */
    private void sendTo(int partition, UUID jobId) {
        kafka.send(Topics.JOBS, partition, jobId.toString(), json.writeValueAsString(new JobMessage(jobId)));
    }

    /**
     * Runs a job through the given partition and waits for it. A partition is read in order, so
     * when this returns, every message sent to that partition before it has been dealt with.
     */
    private void runAMarkerJobOn(int partition) {
        UUID marker = jobs.save(python("print('marker')")).getId();
        sendTo(partition, marker);
        assertThat(awaitFinal(marker).getStatus()).isEqualTo(JobStatus.SUCCEEDED);
    }

    private JobStatus statusOf(UUID id) {
        return jobs.findById(id).orElseThrow().getStatus();
    }

    private Job awaitFinal(UUID id) {
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(100)).until(() -> {
            JobStatus status = statusOf(id);
            return status != JobStatus.QUEUED && status != JobStatus.RUNNING;
        });
        return jobs.findById(id).orElseThrow();
    }

    /** Waits for the END message of the job and returns everything on the output topic about it. */
    private List<JobOutputMessage> awaitEnd(UUID jobId) {
        await().atMost(PATIENCE).until(() -> outputOf(jobId).stream().anyMatch(m -> m.kind() == Kind.END));
        List<JobOutputMessage> messages = outputOf(jobId);
        assertThat(messages.getLast().kind()).as("the last message about the job").isEqualTo(Kind.END);
        return messages;
    }

    private static String textOf(List<JobOutputMessage> pieces, Kind kind) {
        return pieces.stream()
                .filter(piece -> piece.kind() == kind)
                .map(JobOutputMessage::data)
                .collect(Collectors.joining());
    }

    /** Reads the output topic from the start and returns the messages about the job, in order. */
    private List<JobOutputMessage> outputOf(UUID jobId) {
        Map<String, Object> settings = Map.of(
                "bootstrap.servers", String.join(",", kafkaConnection.getBootstrapServers()),
                "key.deserializer", StringDeserializer.class,
                "value.deserializer", StringDeserializer.class);
        List<JobOutputMessage> messages = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(settings)) {
            List<TopicPartition> partitions = consumer.partitionsFor(Topics.JOB_OUTPUT).stream()
                    .map(info -> new TopicPartition(Topics.JOB_OUTPUT, info.partition()))
                    .toList();
            Map<TopicPartition, Long> ends = consumer.endOffsets(partitions);
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < ends.get(partition))) {
                for (ConsumerRecord<String, String> message : consumer.poll(Duration.ofMillis(200))) {
                    if (jobId.toString().equals(message.key())) {
                        messages.add(json.readValue(message.value(), JobOutputMessage.class));
                    }
                }
            }
        }
        return messages;
    }

    /** How many containers exist for the job right now, running or stopped. */
    private int containersOf(UUID jobId) {
        return docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(DockerSandboxRunner.JOB_ID_LABEL, jobId.toString()))
                .exec()
                .size();
    }
}
