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
import io.gommage.api.TestKey;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.api.auth.Caller;
import io.gommage.api.auth.FilesKeys;
import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import io.gommage.jobstore.WorkerRepository;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.ImageContent;
import io.modelcontextprotocol.spec.McpSchema.ResourceLink;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * With the MCP Java SDK's client, over HTTP, as an agent would. Sessions are placed on fake workers,
 * as in SessionApiTests.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            // The fake workers send no heartbeats, so once 15 s had passed, the lost-worker check
            // would end their sessions.
            "gommage.workers.lost-check-every=1h",
            "gommage.sessions.environments.python-pip.languages=python,shell",
            "gommage.sessions.environments.python-pip.network=allowlist",
            "gommage.sessions.environments.python-pip.allowed-hosts=pypi.org,files.pythonhosted.org",
        })
@Import(TestcontainersConfiguration.class)
class McpSessionToolsTests {

    private static final String WORKER = "w1";

    @LocalServerPort
    private int port;

    @Autowired
    private TestKey testKey;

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
                .requestBuilder(HttpRequest.newBuilder().header("Authorization", testKey.bearer()))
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
                .containsOnlyKeys("environment", "size", "idleTimeoutSec", "maxLifetimeSec");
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

        Tool list = tools.get("list_files");
        assertThat(list.inputSchema().get("required")).asInstanceOf(LIST).containsExactly("sessionId");
        Tool get = tools.get("get_file");
        assertThat(get.inputSchema().get("required")).asInstanceOf(LIST).containsExactlyInAnyOrder("sessionId", "path");
        Tool listSessions = tools.get("list_sessions");
        assertThat(listSessions.inputSchema().getOrDefault("required", List.of())).asInstanceOf(LIST).isEmpty();
        // So the model knows which there are.
        assertThat(JsonPath.<List<String>>read(listSessions.inputSchema(), "$.properties.status.enum"))
                .containsExactly("STARTING", "ACTIVE", "ENDED");
        assertThat(List.of(list, get, listSessions)).allSatisfy(tool -> {
            assertThat(tool.annotations().readOnlyHint()).isTrue();
            assertThat(tool.annotations().idempotentHint()).isTrue();
        });

        assertThat(List.of(start, run, end, list, get, listSessions))
                .allSatisfy(tool -> assertThat(tool.annotations().openWorldHint()).isFalse());
    }

    // ---- a session's life -------------------------------------------------------------------

    @Test
    void aSessionIsStartedAtTheSizeItAsksFor() {
        worker(WORKER, 8);

        Map<String, Object> session = answer(call("start_session", Map.of("size", "large")));

        assertThat(session)
                .containsEntry("size", "large")
                .containsEntry("cpuMillicores", 2000)
                .containsEntry("memoryMb", 2048)
                .containsEntry("workspaceMb", 1024)
                .containsEntry("processes", 256);
    }

    @Test
    void aSessionInAnAllowlistEnvironmentSaysWhatItMayReach() {
        worker(WORKER, 8, NetworkLevel.ALLOWLIST);

        Map<String, Object> session = answer(call("start_session", Map.of("environment", "python-pip")));

        assertThat(session)
                .containsEntry("environment", "python-pip")
                .containsEntry("network", "ALLOWLIST")
                .containsEntry("allowedHosts", List.of("pypi.org", "files.pythonhosted.org"));
    }

    @Test
    void aSessionIsStartedRunInAndEndedOnItsWorker() {
        FakeWorker fake = worker(WORKER, 8);
        fake.execAnswer = new Answer(200, """
                {"status": "SUCCEEDED", "failureReason": null, "exitCode": 0, "stdout": "notes.txt\\n",
                 "stderr": "", "outputTruncated": false, "durationMs": 12}""");

        // Started with no arguments at all: python, at the default size, with the default times.
        CallToolResult started = call("start_session", Map.of());
        assertThat(started.isError()).isFalse();
        Map<String, Object> session = answer(started);
        assertThat(session)
                .containsEntry("status", "ACTIVE")
                .containsEntry("environment", "python")
                .containsEntry("network", "OFF")
                .containsEntry("allowedHosts", List.of())
                .containsEntry("size", "small")
                .containsEntry("cpuMillicores", 500)
                .containsEntry("memoryMb", 512)
                .containsEntry("workspaceMb", 256)
                .containsEntry("processes", 64)
                .containsEntry("idleTimeoutSec", 600)
                .containsEntry("maxLifetimeSec", 3600)
                .containsKey("expiresAt")
                .doesNotContainKey("endReason");
        assertThat(session.get("languages")).asInstanceOf(LIST).containsExactly("python", "shell");
        String id = (String) session.get("sessionId");
        // On the host and port the agent called.
        assertThat(session).containsEntry("filesUrl", "http://localhost:" + port + "/api/v1/sessions/" + id + "/files");
        assertThat((String) session.get("filesKey")).startsWith("gmf_");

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
                .containsOnlyKeys("sessionId", "status", "createdBy", "createdAt", "endedAt", "endReason")
                .contains(entry("sessionId", id), entry("status", "ENDED"), entry("endReason", "CLOSED"));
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
    void listSessionsAnswersAsStartSessionDid() {
        worker(WORKER, 8);
        Map<String, Object> older = answer(call("start_session", Map.of()));
        Map<String, Object> newer = answer(call("start_session", Map.of("size", "medium")));

        Map<String, Object> list = answer(call("list_sessions", Map.of()));

        assertThat(list)
                .containsEntry("sessions", List.of(newer, older))
                .containsEntry("page", 0)
                .containsEntry("totalPages", 1)
                .containsEntry("totalSessions", 2);
        assertThat(newer).containsEntry("createdBy", TestKey.NAME).containsKey("createdAt");
    }

    /** Nothing can be run in the others, and after a day there would be many of them. */
    @Test
    void listSessionsShowsOnlyActiveOnesUnlessAskedForOthers() {
        worker(WORKER, 8);
        Map<String, Object> active = answer(call("start_session", Map.of()));
        Map<String, Object> ended = answer(call("end_session", Map.of("sessionId", startedSession())));

        assertThat(answer(call("list_sessions", Map.of()))).containsEntry("sessions", List.of(active));
        assertThat(answer(call("list_sessions", Map.of("status", "ENDED")))).containsEntry("sessions", List.of(ended));
        assertThat(answer(call("list_sessions", Map.of("status", "STARTING")))).containsEntry("sessions", List.of());
    }

    @Test
    void listSessionsGoesOnToTheNextPage() {
        Caller owner = testKey.caller();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i <= ToolResults.PAGE_SIZE; i++) {
            Session session = sessions.save(new Session(owner.accountId(), owner.keyName(), FilesKeys.newKey(), "python",
                    NetworkLevel.OFF, List.of(), "small", 500, 512, 256, 64, 600, 3600, WORKER));
            ids.addFirst(session.getId().toString());
        }

        String first = text(call("list_sessions", Map.of("status", "STARTING")));
        String second = text(call("list_sessions", Map.of("status", "STARTING", "page", 1)));

        assertThat(JsonPath.<Integer>read(first, "$.totalPages")).isEqualTo(2);
        assertThat(JsonPath.<List<String>>read(first, "$.sessions[*].sessionId"))
                .isEqualTo(ids.subList(0, ToolResults.PAGE_SIZE));
        assertThat(JsonPath.<List<String>>read(second, "$.sessions[*].sessionId")).containsExactly(ids.getLast());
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
        assertThat(text(result)).isEqualTo("No worker has room for a small session (768 MB) right now. Try again shortly.");
        // Only the first one.
        assertThat(sessions.count()).isEqualTo(1);
    }

    // ---- files ------------------------------------------------------------------------------

    @Test
    void theListingComesFromTheSessionsWorker() {
        FakeWorker fake = worker(WORKER, 8);
        String id = startedSession();
        fake.files.put("data/sales.csv", "a,b\n".getBytes(StandardCharsets.UTF_8));

        CallToolResult result = call("list_files", Map.of("sessionId", id));

        assertThat(result.isError()).isFalse();
        assertThat(JsonPath.<List<String>>read(text(result), "$.files[*].path")).containsExactly("data/sales.csv");
        assertThat(JsonPath.<Integer>read(text(result), "$.files[0].size")).isEqualTo(4);
        assertThat(JsonPath.<Boolean>read(text(result), "$.truncated")).isFalse();
    }

    @ParameterizedTest
    @MethodSource("images")
    void anImageComesBackAsAnImageForTheModelToSee(String type, byte[] start) {
        FakeWorker fake = worker(WORKER, 8);
        String id = startedSession();
        byte[] image = Arrays.copyOf(start, 50_000);
        // Named as some other type: the image type comes from the bytes.
        fake.files.put("plots/sales.dat", image);

        CallToolResult result = call("get_file", Map.of("sessionId", id, "path", "plots/sales.dat"));

        assertThat(result.isError()).isFalse();
        assertThat(result.content()).singleElement().isInstanceOfSatisfying(ImageContent.class, content -> {
            assertThat(content.mimeType()).isEqualTo(type);
            assertThat(Base64.getDecoder().decode(content.data())).isEqualTo(image);
        });
    }

    static Stream<Arguments> images() {
        return Stream.of(
                arguments("image/png", new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'}),
                arguments("image/jpeg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0}),
                arguments("image/gif", "GIF89a".getBytes(StandardCharsets.US_ASCII)),
                arguments("image/webp", "RIFF\0\0\0\0WEBPVP8 ".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void aTextFileComesBackAsItsText() {
        FakeWorker fake = worker(WORKER, 8);
        String id = startedSession();
        String notes = "Café sales\n" + "x".repeat(60_000);
        fake.files.put("notes.md", notes.getBytes(StandardCharsets.UTF_8));

        CallToolResult result = call("get_file", Map.of("sessionId", id, "path", "./notes.md"));

        assertThat(result.isError()).isFalse();
        assertThat(text(result)).isEqualTo(notes);
    }

    @ParameterizedTest
    @MethodSource("filesNotShown")
    void aFileThatIsNotShownComesBackAsALinkToDownloadIt(String path, byte[] content, String type) {
        FakeWorker fake = worker(WORKER, 8);
        String id = startedSession();
        fake.files.put(path, content);
        String name = path.substring(path.lastIndexOf('/') + 1);
        String url = "http://localhost:" + port + "/api/v1/sessions/" + id + "/files/" + path;
        String filesKey = sessions.findById(UUID.fromString(id)).orElseThrow().getFilesKey();

        CallToolResult result = call("get_file", Map.of("sessionId", id, "path", path));

        assertThat(result.isError()).isFalse();
        assertThat(result.content()).hasSize(2);
        assertThat(((TextContent) result.content().get(0)).text()).isEqualTo(path + " is " + content.length
                + " bytes of " + type + ", which get_file does not show. Download it with: "
                + "curl -H 'Authorization: Bearer " + filesKey + "' -o '" + name + "' '" + url + "'");
        assertThat(result.content().get(1)).isInstanceOfSatisfying(ResourceLink.class, link -> {
            assertThat(link.uri()).isEqualTo(url);
            assertThat(link.name()).isEqualTo(name);
            assertThat(link.size()).isEqualTo(content.length);
            assertThat(link.mimeType()).isEqualTo(type);
        });
    }

    static Stream<Arguments> filesNotShown() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
        return Stream.of(
                arguments("data/big.txt", "a".repeat(64 * 1024 + 1).getBytes(StandardCharsets.UTF_8), "text/plain"),
                arguments("model.bin", new byte[] {'a', 0, 'b'}, "application/octet-stream"),
                arguments("plots/huge.png", Arrays.copyOf(png, 1024 * 1024 + 1), "image/png"),
                arguments("latin1.txt", "Café".getBytes(StandardCharsets.ISO_8859_1), "text/plain"));
    }

    @Test
    void theLinkDownloadsTheFileAndItsCommandIsSafeToRun() throws Exception {
        FakeWorker fake = worker(WORKER, 8);
        String id = startedSession();
        byte[] content = {1, 0, 2, 0, 3};
        fake.files.put("out/it's a;b.bin", content);

        CallToolResult result = call("get_file", Map.of("sessionId", id, "path", "out/it's a;b.bin"));

        String url = "http://localhost:" + port + "/api/v1/sessions/" + id + "/files/out/it%27s%20a%3Bb.bin";
        Matcher command = Pattern.compile("curl -H 'Authorization: (Bearer gmf_\\w+)' -o (.+) (.+)$")
                .matcher(((TextContent) result.content().get(0)).text());
        assertThat(command.find()).isTrue();
        assertThat(command.group(2)).isEqualTo("'it'\\''s a;b.bin'");
        assertThat(command.group(3)).isEqualTo("'" + url + "'");
        assertThat(((ResourceLink) result.content().get(1)).uri()).isEqualTo(url);
        try (HttpClient http = HttpClient.newHttpClient()) {
            HttpRequest request =
                    HttpRequest.newBuilder(URI.create(url)).header("Authorization", command.group(1)).build();
            HttpResponse<byte[]> download = http.send(request, BodyHandlers.ofByteArray());
            assertThat(download.statusCode()).isEqualTo(200);
            assertThat(download.body()).isEqualTo(content);
        }
    }

    @Test
    void aMissingFileIsAToolErrorAndTheSessionGoesOn() {
        worker(WORKER, 8);
        String id = startedSession();

        CallToolResult result = call("get_file", Map.of("sessionId", id, "path", "nope.txt"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("There is no file nope.txt in /workspace");
        assertThat(sessions.findById(UUID.fromString(id)).orElseThrow().getStatus()).isEqualTo(SessionStatus.ACTIVE);
    }

    @Test
    void aPathThatBreaksTheRulesIsAToolErrorAndTheWorkerIsNotAsked() {
        FakeWorker fake = worker(WORKER, 8);
        String id = startedSession();

        CallToolResult result = call("get_file", Map.of("sessionId", id, "path", "../etc/passwd"));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("path must not contain \"..\", but was ../etc/passwd");
        // Only the start.
        assertThat(fake.received()).hasSize(1);
    }

    @Test
    void theFilesOfASessionThatHasEndedAreAToolErrorThatSaysWhy() {
        FakeWorker fake = worker(WORKER, 8);
        String id = startedSession();
        sessions.end(UUID.fromString(id), SessionEndReason.IDLE_TIMEOUT, Instant.now());
        String ended = "Session " + id + " has ended: IDLE_TIMEOUT. Its files are gone. Start a new session with start_session.";

        CallToolResult list = call("list_files", Map.of("sessionId", id));
        CallToolResult get = call("get_file", Map.of("sessionId", id, "path", "notes.txt"));

        assertThat(list.isError()).isTrue();
        assertThat(text(list)).isEqualTo(ended);
        assertThat(get.isError()).isTrue();
        assertThat(text(get)).isEqualTo(ended);
        assertThat(fake.received()).hasSize(1);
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
                arguments(Map.of("environment", "ruby"), "Unknown environment 'ruby'. Available: [python, python-pip]"),
                arguments(Map.of("environment", " "), "environment "),
                arguments(Map.of("size", "huge"), "Unknown size 'huge'. Available: [small, medium, large]"),
                arguments(Map.of("idleTimeoutSec", 0), "limits.idleTimeoutSec "),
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

    /** With a fresh heartbeat. */
    private FakeWorker worker(String id, int maxSessions) {
        return worker(id, maxSessions, NetworkLevel.OFF);
    }

    private FakeWorker worker(String id, int maxSessions, NetworkLevel maxNetwork) {
        FakeWorker fake = new FakeWorker();
        fakes.add(fake);
        workers.register(id, fake.url(), FakeWorker.KEY, maxSessions, 10_000, maxNetwork, Instant.now());
        return fake;
    }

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

    private static Map<String, Object> answer(CallToolResult result) {
        return JsonPath.read(text(result), "$");
    }

    private void assertSameJson(String actual, Object expected) {
        assertThat(json.readTree(actual)).isEqualTo(json.readTree(json.writeValueAsString(expected)));
    }
}
