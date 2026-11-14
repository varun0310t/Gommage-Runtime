package io.gommage.api.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import com.jayway.jsonpath.JsonPath;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.sandbox.DockerSandboxRunner;
import java.io.UnsupportedEncodingException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.ObjectMapper;

/**
 * Runs the whole API against a real PostgreSQL and real job containers: controller, validation,
 * JPA, the Flyway migration, background execution and the Docker sandbox. Needs a running Docker
 * daemon and the sandbox-python image, which the Gradle test task builds first.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class JobApiTests {

    private static final String JOBS = "/api/v1/jobs";
    private static final Set<String> FINAL_STATUSES = Set.of("SUCCEEDED", "FAILED", "TIMED_OUT", "CANCELLED");
    private static final Duration PATIENCE = Duration.ofSeconds(30);

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private JobRepository jobs;

    @Autowired
    private StaleJobRecovery recovery;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private DockerClient docker;

    @DynamicPropertySource
    static void sandboxSettings(DynamicPropertyRegistry registry) {
        // Inside the project folder: Docker Desktop only mounts folders under the home directory.
        registry.add("gommage.sandbox.jobs-dir", () -> Path.of("build", "test-jobs").toAbsolutePath().toString());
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

    // ---- submitting -------------------------------------------------------------------------

    @Test
    void submitAcceptsTheJobAsQueued() throws Exception {
        MvcTestResult result = submit(python("print('hello')"));

        assertThat(result).hasStatus(HttpStatus.ACCEPTED);
        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("QUEUED");
        String id = idOf(result);
        assertThat(result.getResponse().getHeader("Location")).isEqualTo(JOBS + "/" + id);
        assertThat(jobs.findById(UUID.fromString(id))).isPresent();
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

    // ---- running ----------------------------------------------------------------------------

    @Test
    void aJobRunsInAContainerAndItsOutputComesBack() throws Exception {
        String id = idOf(submit(python("print('hello')")));

        MvcTestResult result = awaitFinal(id);

        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("SUCCEEDED");
        assertThat(result).bodyJson().extractingPath("$.failureReason").isNull();
        assertThat(result).bodyJson().extractingPath("$.exitCode").isEqualTo(0);
        assertThat(result).bodyJson().extractingPath("$.stdout").isEqualTo("hello\n");
        assertThat(result).bodyJson().extractingPath("$.stderr").isEqualTo("");
        assertThat(result).bodyJson().extractingPath("$.outputTruncated").isEqualTo(false);
        assertThat(result).bodyJson().extractingPath("$.durationMs").isNotNull();
        Job job = jobs.findById(UUID.fromString(id)).orElseThrow();
        assertThat(job.getCreatedAt()).isBeforeOrEqualTo(job.getStartedAt());
        assertThat(job.getStartedAt()).isBeforeOrEqualTo(job.getFinishedAt());
    }

    @Test
    void theStatusGoesFromQueuedToRunningToSucceeded() throws Exception {
        MvcTestResult submitted = submit(python("import time\ntime.sleep(2)\nprint('done')"));
        assertThat(submitted).bodyJson().extractingPath("$.status").isEqualTo("QUEUED");
        String id = idOf(submitted);

        // While the code sleeps, the job is visibly RUNNING: started, not finished, no result yet.
        await().atMost(PATIENCE).until(() -> statusOf(id).equals("RUNNING"));
        MvcTestResult running = get(id);
        assertThat(running).bodyJson().extractingPath("$.startedAt").isNotNull();
        assertThat(running).bodyJson().extractingPath("$.finishedAt").isNull();
        assertThat(running).bodyJson().extractingPath("$.exitCode").isNull();
        assertThat(running).bodyJson().extractingPath("$.stdout").isNull();

        MvcTestResult finished = awaitFinal(id);
        assertThat(finished).bodyJson().extractingPath("$.status").isEqualTo("SUCCEEDED");
        assertThat(finished).bodyJson().extractingPath("$.stdout").isEqualTo("done\n");
        assertThat(finished).bodyJson().extractingPath("$.finishedAt").isNotNull();
    }

    @Test
    void theCodeCanReadTheStdinOfTheRequest() throws Exception {
        String id = idOf(submit("""
                {"language": "python", "code": "print(input().upper())", "stdin": "hello"}"""));

        assertThat(awaitFinal(id)).bodyJson().extractingPath("$.stdout").isEqualTo("HELLO\n");
    }

    @Test
    void codeThatExitsWithAnErrorFailsTheJob() throws Exception {
        String id = idOf(submit(python("import sys\nprint('oops', file=sys.stderr)\nsys.exit(3)")));

        MvcTestResult result = awaitFinal(id);

        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        assertThat(result).bodyJson().extractingPath("$.failureReason").isEqualTo("NON_ZERO_EXIT");
        assertThat(result).bodyJson().extractingPath("$.exitCode").isEqualTo(3);
        assertThat(result).bodyJson().extractingPath("$.stderr").isEqualTo("oops\n");
    }

    @Test
    void codeThatRunsPastItsTimeLimitTimesOut() throws Exception {
        String id = idOf(submit("""
                {"language": "python", "code": "print('started')\\nwhile True: pass", "limits": {"timeoutSec": 1}}"""));

        MvcTestResult result = awaitFinal(id);

        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("TIMED_OUT");
        assertThat(result).bodyJson().extractingPath("$.failureReason").isNull();
        assertThat(result).bodyJson().extractingPath("$.stdout").isEqualTo("started\n");
    }

    @Test
    void codeThatUsesTooMuchMemoryFailsAsOomKilled() throws Exception {
        String id = idOf(submit("""
                {"language": "python", "code": "x = b'x' * (200 * 1024 * 1024)", "limits": {"memoryMb": 32}}"""));

        MvcTestResult result = awaitFinal(id);

        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        assertThat(result).bodyJson().extractingPath("$.failureReason").isEqualTo("OOM_KILLED");
    }

    @Test
    void outputWithANulCharacterIsStillStored() throws Exception {
        String id = idOf(submit(python("print('a' + chr(0) + 'b')")));

        MvcTestResult result = awaitFinal(id);

        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("SUCCEEDED");
        assertThat(result).bodyJson().extractingPath("$.stdout").isEqualTo("a\uFFFDb\n");
    }

    @Test
    void aBrokenSandboxFailsTheJobWithoutLeakingDetails() throws Exception {
        String id = idOf(submit("{\"language\": \"broken\", \"code\": \"anything\"}"));

        MvcTestResult result = awaitFinal(id);

        assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("FAILED");
        assertThat(result).bodyJson().extractingPath("$.failureReason").isEqualTo("SANDBOX_ERROR");
        assertThat(result).bodyJson().extractingPath("$.stdout").isNull();
        assertThat(result).bodyJson().extractingPath("$.stderr").isNull();
    }

    @Test
    void moreJobsThanThreadsAllFinishWithTheirOwnOutput() throws Exception {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ids.add(idOf(submit(python("print(" + i + ")"))));
        }

        for (int i = 0; i < ids.size(); i++) {
            MvcTestResult result = awaitFinal(ids.get(i));
            assertThat(result).bodyJson().extractingPath("$.status").isEqualTo("SUCCEEDED");
            assertThat(result).bodyJson().extractingPath("$.stdout").isEqualTo(i + "\n");
        }
    }

    // ---- cancelling ------------------------------------------------------------------------

    @Test
    void cancellingARunningJobStopsItAtOnce() throws Exception {
        String id = idOf(submit(slowJob()));
        await().atMost(PATIENCE).until(() -> statusOf(id).equals("RUNNING"));

        MvcTestResult cancelled = cancel(id);

        assertThat(cancelled).hasStatus(HttpStatus.ACCEPTED);
        assertThat(cancelled).bodyJson().extractingPath("$.id").isEqualTo(id);
        assertThat(cancelled).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        MvcTestResult job = get(id);
        assertThat(job).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        assertThat(job).bodyJson().extractingPath("$.finishedAt").isNotNull();
        assertThat(job).bodyJson().extractingPath("$.failureReason").isNull();
        // The container is gone long before the 50 seconds are up, and its end does not
        // overwrite the CANCELLED status.
        await().atMost(Duration.ofSeconds(10)).until(() -> jobContainers() == 0);
        assertThat(statusOf(id)).isEqualTo("CANCELLED");
    }

    @Test
    void cancellingAQueuedJobMeansItNeverRuns() throws Exception {
        // Four slow jobs take all four threads, so the fifth has to wait in line.
        List<String> slow = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            slow.add(idOf(submit(slowJob())));
        }
        for (String id : slow) {
            await().atMost(PATIENCE).until(() -> statusOf(id).equals("RUNNING"));
        }
        String waiting = idOf(submit(python("print('should never run')")));
        assertThat(statusOf(waiting)).isEqualTo("QUEUED");

        assertThat(cancel(waiting)).hasStatus(HttpStatus.ACCEPTED);
        for (String id : slow) {
            assertThat(cancel(id)).hasStatus(HttpStatus.ACCEPTED);
        }

        // With the threads free again the cancelled job would run now, if it were going to.
        await().atMost(Duration.ofSeconds(10)).until(() -> jobContainers() == 0);
        String proof = idOf(submit(python("print('threads are free')")));
        assertThat(awaitFinal(proof)).bodyJson().extractingPath("$.status").isEqualTo("SUCCEEDED");
        MvcTestResult job = get(waiting);
        assertThat(job).bodyJson().extractingPath("$.status").isEqualTo("CANCELLED");
        assertThat(job).bodyJson().extractingPath("$.startedAt").isNull();
        assertThat(job).bodyJson().extractingPath("$.stdout").isNull();
    }

    @Test
    void cancellingAFinishedJobIsAConflict() throws Exception {
        String id = idOf(submit(python("print('hello')")));
        awaitFinal(id);

        assertThat(cancel(id)).hasStatus(HttpStatus.CONFLICT);
        assertThat(statusOf(id)).isEqualTo("SUCCEEDED");
    }

    @Test
    void cancellingTwiceIsAConflictTheSecondTime() throws Exception {
        String id = idOf(submit(slowJob()));

        assertThat(cancel(id)).hasStatus(HttpStatus.ACCEPTED);
        assertThat(cancel(id)).hasStatus(HttpStatus.CONFLICT);
    }

    @Test
    void cancellingAnUnknownJobIs404() {
        assertThat(cancel(UUID.randomUUID().toString())).hasStatus(HttpStatus.NOT_FOUND);
    }

    // ---- recovery after a restart -----------------------------------------------------------

    @Test
    void jobsLeftUnfinishedByAPreviousRunAreFailedAsWorkerLost() {
        // Saved straight to the database, so nothing is going to run them: the state a stopped
        // application leaves behind.
        Job queued = jobs.save(new Job("python", "print(1)", null, 500, 256, 10));
        Job running = jobs.save(new Job("python", "print(2)", null, 500, 256, 10));
        jobs.claim(running.getId(), Instant.now());

        assertThat(recovery.failStaleJobs()).isEqualTo(2);

        for (Job stale : List.of(queued, running)) {
            Job job = jobs.findById(stale.getId()).orElseThrow();
            assertThat(job.getStatus()).isEqualTo(JobStatus.FAILED);
            assertThat(job.getFailureReason()).isEqualTo(FailureReason.WORKER_LOST);
            assertThat(job.getFinishedAt()).isNotNull();
        }
    }

    @Test
    void aFinalStatusIsNeverOverwritten() throws Exception {
        UUID id = UUID.fromString(idOf(submit(python("print('hello')"))));
        awaitFinal(id.toString());

        assertThat(jobs.claim(id, Instant.now())).isZero();
        assertThat(jobs.failAsLost(id, Instant.now())).isZero();
        assertThat(jobs.finish(id, JobStatus.FAILED, FailureReason.SANDBOX_ERROR, 1, "", "", false, 0L, Instant.now()))
                .isZero();
        assertThat(jobs.findById(id).orElseThrow().getStatus()).isEqualTo(JobStatus.SUCCEEDED);
    }

    // ---- reading ----------------------------------------------------------------------------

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
        String succeeded = idOf(submit(python("print('ok')")));
        String failed = idOf(submit(python("raise SystemExit(1)")));
        awaitFinal(succeeded);
        awaitFinal(failed);

        assertThat(mvc.get().uri(JOBS + "?status=SUCCEEDED"))
                .bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactly(succeeded);
        assertThat(mvc.get().uri(JOBS + "?status=FAILED"))
                .bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactly(failed);
        assertThat(mvc.get().uri(JOBS + "?status=QUEUED"))
                .bodyJson().extractingPath("$.jobs").asArray().isEmpty();
        // An empty status means no filter, as in /api/v1/jobs?status=&page=0
        assertThat(mvc.get().uri(JOBS + "?status=&page=0"))
                .bodyJson().extractingPath("$.jobs[*].id").asArray().containsExactlyInAnyOrder(succeeded, failed);
    }

    @ParameterizedTest
    @ValueSource(strings = {"?status=BOGUS", "?page=-1", "?size=0", "?size=101"})
    void listRejectsInvalidParameters(String query) {
        assertThat(mvc.get().uri(JOBS + query)).hasStatus(HttpStatus.BAD_REQUEST);
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** A request body that runs the given Python code with default limits. */
    private String python(String code) {
        return json.writeValueAsString(new SubmitJobRequest("python", code, null, null));
    }

    /** A request body for a job that sleeps for 50 seconds, far longer than any test waits. */
    private String slowJob() {
        return json.writeValueAsString(new SubmitJobRequest(
                "python", "import time\ntime.sleep(50)", null, new SubmitJobRequest.Limits(null, null, 60)));
    }

    private MvcTestResult submit(String body) {
        return mvc.post().uri(JOBS).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult cancel(String id) {
        return mvc.post().uri(JOBS + "/" + id + "/cancel").exchange();
    }

    /** How many job containers exist right now, running or stopped. */
    private int jobContainers() {
        return docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(List.of(DockerSandboxRunner.JOB_ID_LABEL))
                .exec()
                .size();
    }

    private MvcTestResult get(String id) {
        return mvc.get().uri(JOBS + "/" + id).exchange();
    }

    private String statusOf(String id) throws UnsupportedEncodingException {
        return JsonPath.read(get(id).getResponse().getContentAsString(), "$.status");
    }

    /** Polls the job, as a client would, until its status is final. */
    private MvcTestResult awaitFinal(String id) {
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(100)).until(() -> FINAL_STATUSES.contains(statusOf(id)));
        MvcTestResult result = get(id);
        assertThat(result).hasStatusOk();
        return result;
    }

    private static String idOf(MvcTestResult result) throws UnsupportedEncodingException {
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }
}
