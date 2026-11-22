package io.gommage.api.job;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.common.messaging.Topics;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import java.io.UnsupportedEncodingException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the API against a real PostgreSQL and a real Kafka: controller, validation, JPA, the
 * Flyway migrations and the messages it sends. There is no worker here, so no job ever runs;
 * where a test needs a job that is running or finished, it writes that status to the database
 * the way a worker would. Running jobs is covered by the worker's own tests.
 *
 * <p>The API's lost-worker check is set to run only after an hour. The jobs these tests claim name
 * a worker that has no row, so the check would fail them as WORKER_LOST.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "gommage.workers.lost-check-every=1h")
class JobApiTests {

    private static final String JOBS = "/api/v1/jobs";
    private static final String WORKER = "some-worker";

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JobRepository jobs;

    @Autowired
    private JsonMapper json;

    @Autowired
    private KafkaConnectionDetails kafka;

    @BeforeEach
    void deleteJobs() {
        jobs.deleteAll();
    }

    // ---- submitting -------------------------------------------------------------------------

    @Test
    void submitStoresTheJobAsQueuedAndPutsItsIdOnTheJobsTopic() throws Exception {
        MvcTestResult result = submit(python("print('hello')"));

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("QUEUED");
        String id = idOf(result);
        assertThat(result.getResponse().getHeader("Location")).isEqualTo(JOBS + "/" + id);
        assertThat(jobs.findById(UUID.fromString(id)).orElseThrow().getStatus()).isEqualTo(JobStatus.QUEUED);

        // The message carries the id and nothing else: the code stays in PostgreSQL.
        List<String> messages = messagesAbout(Topics.JOBS, id);
        assertThat(messages).hasSize(1);
        assertThat(json.readTree(messages.get(0))).isEqualTo(json.readTree("{\"jobId\": \"" + id + "\"}"));
    }

    @Test
    void submitStoresTheRequestAndFillsMissingLimitsWithDefaults() throws Exception {
        String id = idOf(submit("""
                {"language": "python", "code": "print(input())", "stdin": "hi", "limits": {"memoryMb": 512}}"""));

        Job job = jobs.findById(UUID.fromString(id)).orElseThrow();
        assertThat(job.getLanguage()).isEqualTo("python");
        assertThat(job.getCode()).isEqualTo("print(input())");
        assertThat(job.getStdin()).isEqualTo("hi");
        assertThat(job.getCpuMillicores()).isEqualTo(500);
        assertThat(job.getMemoryMb()).isEqualTo(512);
        assertThat(job.getTimeoutSec()).isEqualTo(10);
        assertThat(job.getAttempt()).isZero();
        assertThat(job.getWorkerId()).isNull();
    }

    @Test
    void submitAcceptsLimitsAtTheServerMaximum() {
        assertThat(submit("""
                {"language": "python", "code": "x = 1", "limits": {"cpuMillicores": 2000, "memoryMb": 1024, "timeoutSec": 60}}"""))
                .hasStatus(HttpStatus.ACCEPTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"code\": \"print(1)\"}",
        "{\"language\": \"python\"}",
        "{\"language\": \"python\", \"code\": \"  \"}",
        "{\"language\": \"ruby\", \"code\": \"puts 1\"}",
        "{\"language\": \"python\", \"code\": \"x\", \"limits\": {\"cpuMillicores\": 2001}}",
        "{\"language\": \"python\", \"code\": \"x\", \"limits\": {\"memoryMb\": 1025}}",
        "{\"language\": \"python\", \"code\": \"x\", \"limits\": {\"timeoutSec\": 61}}",
        "{\"language\": \"python\", \"code\": \"x\", \"limits\": {\"memoryMb\": 0}}",
        "{\"language\": \"python\", \"code\": \"x = '\\u0000'\"}",
        "{\"language\": \"python\", \"code\": \"x\", \"stdin\": \"\\u0000\"}",
        "{\"language\": \"python\", \"code\": ",
    })
    void submitRejectsAnInvalidRequest(String body) {
        assertThat(submit(body)).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(jobs.count()).isZero();
    }

    @Test
    void submitRejectsCodeOverTheSizeLimit() {
        MvcTestResult result = submit(python("#".repeat(65537)));

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(jobs.count()).isZero();
    }

    @Test
    void aValidationErrorNamesTheField() {
        MvcTestResult result = submit("{\"language\": \"python\"}");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors.code").isNotNull();
    }

    // ---- reading ----------------------------------------------------------------------------

    @Test
    void getShowsAQueuedJobWithNoResultYet() throws Exception {
        String id = idOf(submit(python("print('hello')")));

        MvcTestResult result = get(id);

        assertThat(result).hasStatusOk();
        assertThat(result).bodyJson().extractingPath("$.id").isEqualTo(id);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("QUEUED");
        assertThat(result).bodyJson().extractingPath("$.createdAt").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.startedAt").isNull();
        assertThat(result).bodyJson().extractingPath("$.finishedAt").isNull();
        assertThat(result).bodyJson().extractingPath("$.exitCode").isNull();
        assertThat(result).bodyJson().extractingPath("$.stdout").isNull();
    }

    @Test
    void getShowsWhatAWorkerWroteAsTheJobRan() throws Exception {
        String id = idOf(submit(python("print('hello')")));

        claim(id);
        MvcTestResult running = get(id);
        assertThat(running).bodyJson().extractingPath("$.status").isEqualTo("RUNNING");
        assertThat(running).bodyJson().extractingPath("$.startedAt").isNotNull();
        assertThat(running).bodyJson().extractingPath("$.finishedAt").isNull();

        jobs.finish(uuid(id), WORKER, JobStatus.FAILED, FailureReason.NON_ZERO_EXIT, 3, "out\n", "err\n", true, 412L, Instant.now());
        MvcTestResult finished = get(id);
        assertThat(finished).bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        assertThat(finished).bodyJson().extractingPath("$.failureReason").isEqualTo("NON_ZERO_EXIT");
        assertThat(finished).bodyJson().extractingPath("$.exitCode").isEqualTo(3);
        assertThat(finished).bodyJson().extractingPath("$.stdout").isEqualTo("out\n");
        assertThat(finished).bodyJson().extractingPath("$.stderr").isEqualTo("err\n");
        assertThat(finished).bodyJson().extractingPath("$.outputTruncated").isEqualTo(true);
        assertThat(finished).bodyJson().extractingPath("$.durationMs").isEqualTo(412);
        assertThat(finished).bodyJson().extractingPath("$.finishedAt").isNotNull();
    }

    @Test
    void getReturns404ForAnUnknownJob() {
        assertThat(mvc.get().uri(JOBS + "/" + UUID.randomUUID())).hasStatus(HttpStatus.NOT_FOUND);
    }

    @Test
    void getReturns400ForAnIdThatIsNotAUuid() {
        assertThat(mvc.get().uri(JOBS + "/not-a-uuid")).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void listReturnsJobsNewestFirstInPages() throws Exception {
        String first = idOf(submit(python("print(1)")));
        String second = idOf(submit(python("print(2)")));
        String third = idOf(submit(python("print(3)")));

        MvcTestResult pageOne = mvc.get().uri(JOBS + "?size=2").exchange();
        assertThat(pageOne).hasStatusOk();
        assertThat(pageOne).bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactly(third, second);
        assertThat(pageOne).bodyJson().extractingPath("$.totalJobs").isEqualTo(3);
        assertThat(pageOne).bodyJson().extractingPath("$.totalPages").isEqualTo(2);

        MvcTestResult pageTwo = mvc.get().uri(JOBS + "?size=2&page=1").exchange();
        assertThat(pageTwo).bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactly(first);
    }

    @Test
    void listFiltersByStatus() throws Exception {
        String queued = idOf(submit(python("print('waiting')")));
        String succeeded = idOf(submit(python("print('ok')")));
        succeed(succeeded);

        assertThat(mvc.get().uri(JOBS + "?status=SUCCEEDED"))
                .bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactly(succeeded);
        assertThat(mvc.get().uri(JOBS + "?status=QUEUED"))
                .bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactly(queued);
        assertThat(mvc.get().uri(JOBS + "?status=FAILED"))
                .bodyJson().extractingPath("$.jobs").asArray().isEmpty();
        // An empty status means no filter, as in /api/v1/jobs?status=&page=0
        assertThat(mvc.get().uri(JOBS + "?status=&page=0"))
                .bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactlyInAnyOrder(queued, succeeded);
    }

    @ParameterizedTest
    @ValueSource(strings = {"?status=BOGUS", "?page=-1", "?size=0", "?size=101"})
    void listRejectsInvalidParameters(String query) {
        assertThat(mvc.get().uri(JOBS + query)).hasStatus(HttpStatus.BAD_REQUEST);
    }

    // ---- cancelling -------------------------------------------------------------------------

    @Test
    void cancellingAQueuedJobMarksItCancelledAndTellsTheWorkers() throws Exception {
        String id = idOf(submit(python("print('hello')")));

        MvcTestResult cancelled = cancel(id);

        assertThat(cancelled).hasStatus(HttpStatus.ACCEPTED);
        assertThat(cancelled).bodyJson().extractingPath("$.id").isEqualTo(id);
        assertThat(cancelled).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        MvcTestResult job = get(id);
        assertThat(job).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        assertThat(job).bodyJson().extractingPath("$.finishedAt").isNotNull();
        assertThat(job).bodyJson().extractingPath("$.startedAt").isNull();

        List<String> signals = messagesAbout(Topics.JOB_CONTROL, id);
        assertThat(signals).hasSize(1);
        assertThat(json.readTree(signals.get(0)))
                .isEqualTo(json.readTree("{\"jobId\": \"" + id + "\", \"action\": \"CANCEL\"}"));

        // And the end of the job is announced, for clients watching its output.
        List<String> output = messagesAbout(Topics.JOB_OUTPUT, id);
        assertThat(output).hasSize(1);
        assertThat(json.readTree(output.get(0)).get("kind").asString()).isEqualTo("END");
    }

    @Test
    void cancellingARunningJobMarksItCancelledAndTellsTheWorkers() throws Exception {
        String id = idOf(submit(python("import time\ntime.sleep(50)")));
        claim(id);

        assertThat(cancel(id)).hasStatus(HttpStatus.ACCEPTED);

        assertThat(statusOf(id)).isEqualTo("CANCELLED");
        assertThat(messagesAbout(Topics.JOB_CONTROL, id)).hasSize(1);
        // A worker that finishes the job after the cancel cannot overwrite it.
        assertThat(jobs.finish(uuid(id), WORKER, JobStatus.SUCCEEDED, null, 0, "late\n", "", false, 5L, Instant.now()))
                .isZero();
        assertThat(statusOf(id)).isEqualTo("CANCELLED");
    }

    @Test
    void cancellingAFinishedJobIsAConflict() throws Exception {
        String id = idOf(submit(python("print('hello')")));
        succeed(id);

        assertThat(cancel(id)).hasStatus(HttpStatus.CONFLICT);
        assertThat(statusOf(id)).isEqualTo("SUCCEEDED");
    }

    @Test
    void cancellingTwiceIsAConflictTheSecondTime() throws Exception {
        String id = idOf(submit(python("print('hello')")));

        assertThat(cancel(id)).hasStatus(HttpStatus.ACCEPTED);
        assertThat(cancel(id)).hasStatus(HttpStatus.CONFLICT);
    }

    @Test
    void cancellingAnUnknownJobIs404() {
        assertThat(cancel(UUID.randomUUID().toString())).hasStatus(HttpStatus.NOT_FOUND);
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** A request body that runs the given Python code with default limits. */
    private String python(String code) {
        return json.writeValueAsString(new SubmitJobRequest("python", code, null, null));
    }

    private MvcTestResult submit(String body) {
        return mvc.post().uri(JOBS).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult get(String id) {
        return mvc.get().uri(JOBS + "/" + id).exchange();
    }

    private MvcTestResult cancel(String id) {
        return mvc.post().uri(JOBS + "/" + id + "/cancel").exchange();
    }

    private String statusOf(String id) throws UnsupportedEncodingException {
        return JsonPath.read(get(id).getResponse().getContentAsString(), "$.status");
    }

    /** Does what a worker does when it takes a job. */
    private void claim(String id) {
        assertThat(jobs.claim(uuid(id), WORKER, Instant.now())).isEqualTo(1);
    }

    /** Does what a worker does for a job that ran and printed hello. */
    private void succeed(String id) {
        claim(id);
        assertThat(jobs.finish(uuid(id), WORKER, JobStatus.SUCCEEDED, null, 0, "hello\n", "", false, 12L, Instant.now()))
                .isEqualTo(1);
    }

    private static UUID uuid(String id) {
        return UUID.fromString(id);
    }

    private static String idOf(MvcTestResult result) throws UnsupportedEncodingException {
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    /**
     * Reads the topic from the start and returns the values of the messages keyed by the job id.
     * The API waits for the broker to store a message before it answers, so by the time a test
     * calls this, the message is there to be read.
     */
    private List<String> messagesAbout(String topic, String jobId) {
        Map<String, Object> settings = Map.of(
                "bootstrap.servers", String.join(",", kafka.getBootstrapServers()),
                "key.deserializer", StringDeserializer.class,
                "value.deserializer", StringDeserializer.class);
        List<String> values = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(settings)) {
            List<TopicPartition> partitions = consumer.partitionsFor(topic).stream()
                    .map(info -> new TopicPartition(topic, info.partition()))
                    .toList();
            Map<TopicPartition, Long> ends = consumer.endOffsets(partitions);
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < ends.get(partition))) {
                for (ConsumerRecord<String, String> message : consumer.poll(Duration.ofMillis(200))) {
                    if (jobId.equals(message.key())) {
                        values.add(message.value());
                    }
                }
            }
        }
        return values;
    }
}
