package io.gommage.api.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.LIST;
import static org.assertj.core.api.InstanceOfAssertFactories.MAP;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.jayway.jsonpath.JsonPath;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/**
 * The job tools, called the way an agent calls them: with the MCP Java SDK's client, over HTTP,
 * against the API on a random port.
 *
 * <p>There is no worker here, so no job ever runs. Where a test needs a job to end, it plays the
 * worker as JobApiTests does: it takes the job and writes its result to the database. run_code then
 * reads that result as it would read a real worker's.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            // Short, so that the test of a run that has not ended in time is quick.
            "gommage.mcp.max-wait=3s",
            // Shorter than max-wait, to show that it does not cut a long tool call short.
            "spring.ai.mcp.server.request-timeout=1s",
            // As in JobApiTests: the jobs these tests take name a worker that has no row, and the
            // lost-worker check would fail them.
            "gommage.workers.lost-check-every=1h"
        })
@Import(TestcontainersConfiguration.class)
class McpJobToolsTests {

    private static final String WORKER = "some-worker";

    @LocalServerPort
    private int port;

    @Autowired
    private JobRepository jobs;

    private McpSyncClient client;

    @BeforeEach
    void connect() {
        jobs.deleteAll();
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                .endpoint("/mcp")
                .build();
        client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
        client.initialize();
    }

    @AfterEach
    void disconnect() {
        client.close();
    }

    // ---- the tool list ----------------------------------------------------------------------

    @Test
    void theToolListShowsWhatEachToolNeedsAndHowItTouchesTheWorld() {
        Map<String, Tool> tools = client.listTools().tools().stream()
                .collect(Collectors.toMap(Tool::name, Function.identity()));

        Tool runCode = tools.get("run_code");
        assertThat(runCode.title()).isEqualTo("Run code");
        assertThat(runCode.inputSchema().get("properties"))
                .asInstanceOf(MAP)
                .containsOnlyKeys("language", "code", "stdin", "timeoutSec", "memoryMb", "cpuMillicores");
        assertThat(runCode.inputSchema().get("required")).asInstanceOf(LIST).containsExactlyInAnyOrder("language", "code");
        // It adds a job, changes nothing that is there already, and reaches nothing outside Gommage.
        assertThat(runCode.annotations().readOnlyHint()).isFalse();
        assertThat(runCode.annotations().destructiveHint()).isFalse();
        assertThat(runCode.annotations().openWorldHint()).isFalse();

        Tool getJob = tools.get("get_job");
        assertThat(getJob.title()).isEqualTo("Get a job");
        assertThat(getJob.inputSchema().get("required")).asInstanceOf(LIST).containsExactly("jobId");
        assertThat(getJob.annotations().readOnlyHint()).isTrue();
        assertThat(getJob.annotations().openWorldHint()).isFalse();
    }

    // ---- run_code ---------------------------------------------------------------------------

    @Test
    void runCodeAnswersWithTheResultOnceTheJobHasEnded() throws Exception {
        CompletableFuture<UUID> worker = workerRunsTheNextJob(JobStatus.SUCCEEDED, null, 0, "4\n", "");

        CallToolResult result = call("run_code", Map.of(
                "language", "python", "code", "print(2 + 2)", "timeoutSec", 5, "memoryMb", 128, "cpuMillicores", 250));

        UUID id = worker.get(10, TimeUnit.SECONDS);
        assertThat(result.isError()).isFalse();
        assertThat(answer(result))
                .containsEntry("jobId", id.toString())
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("exitCode", 0)
                .containsEntry("stdout", "4\n")
                .containsEntry("stderr", "")
                .containsEntry("outputTruncated", false)
                .containsEntry("durationMs", 180)
                // Only for a FAILED job, and for a job that has not ended.
                .doesNotContainKeys("failureReason", "note");

        // Stored as POST /api/v1/jobs would store it, with the limits asked for.
        Job job = jobs.findById(id).orElseThrow();
        assertThat(job.getLanguage()).isEqualTo("python");
        assertThat(job.getCode()).isEqualTo("print(2 + 2)");
        assertThat(job.getTimeoutSec()).isEqualTo(5);
        assertThat(job.getMemoryMb()).isEqualTo(128);
        assertThat(job.getCpuMillicores()).isEqualTo(250);
    }

    @Test
    void aProgramThatFailsIsAResultNotAToolError() throws Exception {
        CompletableFuture<UUID> worker =
                workerRunsTheNextJob(JobStatus.FAILED, FailureReason.NON_ZERO_EXIT, 1, "", "ZeroDivisionError\n");

        CallToolResult result = call("run_code", Map.of("language", "python", "code", "1 / 0"));

        worker.get(10, TimeUnit.SECONDS);
        // The tool did its work. It is the program that failed, and the result says how.
        assertThat(result.isError()).isFalse();
        assertThat(answer(result))
                .containsEntry("status", "FAILED")
                .containsEntry("failureReason", "NON_ZERO_EXIT")
                .containsEntry("exitCode", 1)
                .containsEntry("stderr", "ZeroDivisionError\n");
    }

    @ParameterizedTest
    @MethodSource("runsThatBreakARule")
    void aRunThatBreaksARuleIsAToolErrorAndNothingIsStored(Map<String, Object> arguments, String error) {
        CallToolResult result = call("run_code", arguments);

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains(error);
        assertThat(jobs.count()).isZero();
    }

    /**
     * The arguments, and what the error says.
     *
     * <p>A missing argument, or one of the wrong type, never reaches the tool: the MCP library checks
     * the arguments against the tool's input schema first. The schema cannot say that code must not
     * be blank, so the tool checks that with the validator. For those, only the field's name is
     * checked here: the rest of the message is the validator's, in the JVM's language.
     */
    static Stream<Arguments> runsThatBreakARule() {
        return Stream.of(
                arguments(Map.of("language", "ruby", "code", "puts 1"), "Unsupported language 'ruby'. Supported: [python]"),
                arguments(Map.of("code", "print(1)"), "required property 'language' not found"),
                arguments(Map.of("language", "python", "code", "x = 1", "timeoutSec", "ten"), "timeoutSec"),
                arguments(Map.of("language", "python", "code", "  "), "code "),
                arguments(Map.of("language", "python", "code", "x = 1", "timeoutSec", 0), "limits.timeoutSec "),
                arguments(Map.of("language", "python", "code", "x = 1", "memoryMb", 1025), "limits.memoryMb must be at most 1024"),
                arguments(Map.of("language", "python", "code", "x = '\0'"), "code and stdin must not contain the NUL character"));
    }

    @Test
    void aRunThatHasNotEndedInTimeComesBackWithItsJobIdForGetJob() {
        // No worker takes the job, so it is still QUEUED when the wait runs out.
        long started = System.nanoTime();
        CallToolResult result = call("run_code", Map.of("language", "python", "code", "print('slow')"));

        // The call lasted max-wait, longer than spring.ai.mcp.server.request-timeout, and still answered.
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofSeconds(3));
        assertThat(result.isError()).isFalse();
        Map<String, Object> answer = answer(result);
        assertThat(answer).containsEntry("status", "QUEUED").containsKey("jobId").doesNotContainKey("exitCode");
        assertThat((String) answer.get("note")).contains("get_job");
        String id = (String) answer.get("jobId");

        claim(UUID.fromString(id));
        assertThat(answer(call("get_job", Map.of("jobId", id))))
                .containsEntry("status", "RUNNING")
                .containsKey("note");

        finish(UUID.fromString(id), JobStatus.SUCCEEDED, null, 0, "slow\n", "");
        assertThat(answer(call("get_job", Map.of("jobId", id))))
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("stdout", "slow\n")
                .doesNotContainKey("note");
    }

    // ---- get_job ----------------------------------------------------------------------------

    @Test
    void getJobWithAnUnknownIdIsAToolError() {
        UUID id = UUID.randomUUID();

        CallToolResult result = call("get_job", Map.of("jobId", id.toString()));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("No job with id " + id);
    }

    @Test
    void getJobWithAnIdThatIsNotAUuidIsAToolError() {
        CallToolResult result = call("get_job", Map.of("jobId", "not-a-uuid"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("jobId must be a UUID");
    }

    // ---- helpers ----------------------------------------------------------------------------

    private CallToolResult call(String tool, Map<String, Object> arguments) {
        return client.callTool(new CallToolRequest(tool, arguments));
    }

    /** The answer's one text content. */
    private static String text(CallToolResult result) {
        assertThat(result.content()).hasSize(1);
        return ((TextContent) result.content().get(0)).text();
    }

    /** The answer's JSON, as a map. */
    private static Map<String, Object> answer(CallToolResult result) {
        return JsonPath.read(text(result), "$");
    }

    /**
     * Plays the worker for the next job that run_code submits: waits for the job to be stored,
     * takes it, and writes the result a worker would write once the code had run.
     *
     * @return the job's id, once the result is written
     */
    private CompletableFuture<UUID> workerRunsTheNextJob(
            JobStatus status, FailureReason failureReason, Integer exitCode, String stdout, String stderr) {
        return CompletableFuture.supplyAsync(() -> {
            List<UUID> submitted = await().atMost(Duration.ofSeconds(10))
                    .pollInterval(Duration.ofMillis(20))
                    .until(jobs::findUnfinishedIds, ids -> !ids.isEmpty());
            UUID id = submitted.get(0);
            claim(id);
            finish(id, status, failureReason, exitCode, stdout, stderr);
            return id;
        });
    }

    /** Does what a worker does when it takes a job. */
    private void claim(UUID id) {
        assertThat(jobs.claim(id, WORKER, Instant.now())).isEqualTo(1);
    }

    /** Does what a worker does once the code has run. */
    private void finish(
            UUID id, JobStatus status, FailureReason failureReason, Integer exitCode, String stdout, String stderr) {
        assertThat(jobs.finish(id, WORKER, status, failureReason, exitCode, stdout, stderr, false, 180L, Instant.now()))
                .isEqualTo(1);
    }
}
