package io.gommage.api.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.InstanceOfAssertFactories.LIST;
import static org.assertj.core.api.InstanceOfAssertFactories.MAP;
import static org.assertj.core.groups.Tuple.tuple;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.jayway.jsonpath.JsonPath;
import io.gommage.api.FakeWorker;
import io.gommage.api.FakeWorker.Answer;
import io.gommage.api.FakeWorker.Received;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.SessionEndReason;
import io.gommage.jobstore.SessionRepository;
import io.gommage.jobstore.WorkerRepository;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * The session tools, called the way an agent calls them: with the MCP Java SDK's client, over HTTP,
 * against the API on a random port.
 *
 * <p>Sessions are placed on fake workers, as in SessionApiTests: small HTTP servers in the test that
 * answer the way a worker's internal port does, each with a row in the workers table.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        // The fake workers send no heartbeats, so once 15 s had passed, the lost-worker check would
        // end their sessions.
        properties = "gommage.workers.lost-check-every=1h")
@Import(TestcontainersConfiguration.class)
class McpSessionToolsTests {

    private static final String WORKER = "w1";

    @LocalServerPort
    private int port;

    @Autowired
    private SessionRepository sessions;

    @Autowired
    private WorkerRepository workers;

    @Autowired
    private JsonMapper json;

    private final List<FakeWorker> fakes = new ArrayList<>();

    private McpSyncClient client;

    @BeforeEach
    void connect() {
        sessions.deleteAll();
        workers.deleteAll();
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder("http://localhost:" + port)
                .endpoint("/mcp")
                .build();
        client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(30)).build();
        client.initialize();
    }

    @AfterEach
    void disconnect() {
        client.close();
        fakes.forEach(FakeWorker::close);
    }

    // ---- the tool list ----------------------------------------------------------------------

    @Test
    void theToolListShowsWhatEachSessionToolNeedsAndHowItTouchesTheWorld() {
        Map<String, Tool> tools = client.listTools().tools().stream()
                .collect(Collectors.toMap(Tool::name, Function.identity()));

        Tool start = tools.get("start_session");
        assertThat(start.inputSchema().get("properties"))
                .asInstanceOf(MAP)
                .containsOnlyKeys("environment", "cpuMillicores", "memoryMb", "idleTimeoutSec", "maxLifetimeSec");
        // Every argument has a default.
        assertThat(start.inputSchema().getOrDefault("required", List.of())).asInstanceOf(LIST).isEmpty();
        assertThat(start.annotations().destructiveHint()).isFalse();

        Tool run = tools.get("run_in_session");
        assertThat(run.inputSchema().get("required"))
                .asInstanceOf(LIST)
                .containsExactlyInAnyOrder("sessionId", "language", "code");
        // The code can change or delete the files earlier runs left.
        assertThat(run.annotations().destructiveHint()).isTrue();
        assertThat(run.annotations().idempotentHint()).isFalse();

        Tool end = tools.get("end_session");
        assertThat(end.inputSchema().get("required")).asInstanceOf(LIST).containsExactly("sessionId");
        assertThat(end.annotations().destructiveHint()).isTrue();
        assertThat(end.annotations().idempotentHint()).isTrue();

        assertThat(List.of(start, run, end)).allSatisfy(tool -> assertThat(tool.annotations().openWorldHint()).isFalse());
    }

    // ---- a session's life -------------------------------------------------------------------

    @Test
    void aSessionIsStartedRunInAndEndedOnItsWorker() {
        FakeWorker fake = worker(WORKER, 8);
        fake.execAnswer = new Answer(200, """
                {"status": "SUCCEEDED", "failureReason": null, "exitCode": 0, "stdout": "notes.txt\\n",
                 "stderr": "", "outputTruncated": false, "durationMs": 12}""");

        // Started with no arguments at all: python, with the default limits.
        CallToolResult started = call("start_session", Map.of());
        assertThat(started.isError()).isFalse();
        Map<String, Object> session = answer(started);
        assertThat(session)
                .containsEntry("status", "ACTIVE")
                .containsEntry("environment", "python")
                .containsEntry("cpuMillicores", 500)
                .containsEntry("memoryMb", 512)
                .containsEntry("idleTimeoutSec", 600)
                .containsEntry("maxLifetimeSec", 3600)
                .containsKey("expiresAt")
                .doesNotContainKey("endReason");
        assertThat(session.get("languages")).asInstanceOf(LIST).containsExactly("python", "shell");
        String id = (String) session.get("sessionId");

        CallToolResult ran = call("run_in_session", Map.of("sessionId", id, "language", "shell", "code", "ls"));
        assertThat(ran.isError()).isFalse();
        assertThat(answer(ran))
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("exitCode", 0)
                .containsEntry("stdout", "notes.txt\n")
                .doesNotContainKey("failureReason");

        CallToolResult ended = call("end_session", Map.of("sessionId", id));
        assertThat(ended.isError()).isFalse();
        assertThat(answer(ended))
                .containsOnly(entry("sessionId", id), entry("status", "ENDED"), entry("endReason", "CLOSED"));
        assertThat(sessions.findById(UUID.fromString(id)).orElseThrow().getEndReason())
                .isEqualTo(SessionEndReason.CLOSED);

        // The worker was asked to start the session, run the exec and remove the container.
        assertThat(fake.received())
                .extracting(Received::method, Received::path)
                .containsExactly(
                        tuple("POST", "/internal/sessions"),
                        tuple("POST", "/internal/sessions/" + id + "/exec"),
                        tuple("DELETE", "/internal/sessions/" + id));
        // With the default time limit, since the run asked for none.
        assertSameJson(fake.received().get(1).body(), new ExecRequest("shell", "ls", null, 10));

        // Ending it again is no error, and the answer stays the same.
        assertThat(text(call("end_session", Map.of("sessionId", id)))).isEqualTo(text(ended));
    }

    @Test
    void aRunInASessionThatHasEndedIsAToolErrorThatSaysWhy() {
        FakeWorker fake = worker(WORKER, 8);
        String id = startedSession();
        sessions.end(UUID.fromString(id), SessionEndReason.IDLE_TIMEOUT, Instant.now());

        CallToolResult result = call("run_in_session", Map.of("sessionId", id, "language", "shell", "code", "ls"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo(
                "Session " + id + " has ended: IDLE_TIMEOUT. Its files are gone. Start a new session with start_session.");
        // Only the start: the worker was not asked to run anything.
        assertThat(fake.received()).hasSize(1);
    }

    @Test
    void aRunInABusySessionIsAToolErrorWithTheWorkersMessage() {
        FakeWorker fake = worker(WORKER, 8);
        String id = startedSession();
        fake.execAnswer = new Answer(429, """
                {"status": 429, "detail": "Session already has an exec running and 4 waiting. Try again later."}""");

        CallToolResult result = call("run_in_session", Map.of("sessionId", id, "language", "shell", "code", "ls"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("Session already has an exec running and 4 waiting. Try again later.");
    }

    @Test
    void anUnknownSessionIsAToolError() {
        UUID unknown = UUID.randomUUID();

        CallToolResult run = call("run_in_session", Map.of("sessionId", unknown.toString(), "language", "shell", "code", "ls"));
        CallToolResult end = call("end_session", Map.of("sessionId", unknown.toString()));
        CallToolResult notAnId = call("end_session", Map.of("sessionId", "not-a-uuid"));

        assertThat(run.isError()).isTrue();
        assertThat(text(run)).isEqualTo("Session " + unknown + " not found");
        assertThat(end.isError()).isTrue();
        assertThat(text(end)).isEqualTo("Session " + unknown + " not found");
        assertThat(notAnId.isError()).isTrue();
        assertThat(text(notAnId)).isEqualTo("sessionId must be a UUID");
    }

    @Test
    void withNoLiveWorkerWithRoomStartingASessionIsAToolError() {
        worker("full", 1);
        startedSession();

        CallToolResult result = call("start_session", Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("No worker has room for another session right now. Try again shortly.");
        // Only the first one.
        assertThat(sessions.count()).isEqualTo(1);
    }

    // ---- rules ------------------------------------------------------------------------------

    @ParameterizedTest
    @MethodSource("startsThatBreakARule")
    void aStartThatBreaksARuleIsAToolErrorAndNoWorkerIsAsked(Map<String, Object> arguments, String error) {
        FakeWorker fake = worker(WORKER, 8);

        CallToolResult result = call("start_session", arguments);

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains(error);
        assertThat(sessions.count()).isZero();
        assertThat(fake.received()).isEmpty();
    }

    /**
     * The arguments, and what the error says. Where the validator checks the rule, as for a blank
     * environment, only the field's name is checked: the rest of the message is the validator's, in
     * the JVM's language.
     */
    static Stream<Arguments> startsThatBreakARule() {
        return Stream.of(
                arguments(Map.of("environment", "ruby"), "Unknown environment 'ruby'. Available: [python]"),
                arguments(Map.of("environment", " "), "environment "),
                arguments(Map.of("memoryMb", 0), "limits.memoryMb "),
                arguments(Map.of("idleTimeoutSec", 601), "limits.idleTimeoutSec must be at most 600"));
    }

    @ParameterizedTest
    @MethodSource("runsThatBreakARule")
    void aRunThatBreaksARuleIsAToolErrorAndTheWorkerIsNotAsked(Map<String, Object> arguments, String error) {
        FakeWorker fake = worker(WORKER, 8);
        Map<String, Object> withSession = new HashMap<>(arguments);
        withSession.put("sessionId", startedSession());

        CallToolResult result = call("run_in_session", withSession);

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains(error);
        // Only the start.
        assertThat(fake.received()).hasSize(1);
    }

    /** As {@link #startsThatBreakARule()}, for a run. */
    static Stream<Arguments> runsThatBreakARule() {
        return Stream.of(
                arguments(Map.of("language", "ruby", "code", "puts 1"), "cannot run 'ruby'. It can run: [python, shell]"),
                arguments(Map.of("language", "shell", "code", " "), "code "),
                arguments(Map.of("language", "shell", "code", "ls", "timeoutSec", 0), "timeoutSec "),
                arguments(Map.of("language", "shell", "code", "ls", "timeoutSec", 61), "timeoutSec must be at most 60"));
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** A fake worker with a fresh heartbeat and room for the given number of sessions. */
    private FakeWorker worker(String id, int maxSessions) {
        FakeWorker fake = new FakeWorker();
        fakes.add(fake);
        workers.register(id, fake.url(), maxSessions, Instant.now());
        return fake;
    }

    /** Starts a session with start_session and returns its id. */
    private String startedSession() {
        CallToolResult result = call("start_session", Map.of());
        assertThat(result.isError()).isFalse();
        return (String) answer(result).get("sessionId");
    }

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

    private void assertSameJson(String actual, Object expected) {
        assertThat(json.readTree(actual)).isEqualTo(json.readTree(json.writeValueAsString(expected)));
    }
}
