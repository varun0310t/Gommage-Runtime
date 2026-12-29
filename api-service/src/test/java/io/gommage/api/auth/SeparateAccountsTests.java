package io.gommage.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import com.jayway.jsonpath.JsonPath;
import io.gommage.api.FakeWorker;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.session.NetworkLevel;
import io.gommage.jobstore.WorkerRepository;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

/**
 * The agents of one account share its jobs and sessions. For every other account, these do not
 * exist. The endpoints and tools come from the running application, so one added later is checked too.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        // The fake worker sends no heartbeats, so the check would end its sessions.
        properties = "gommage.workers.lost-check-every=1h")
@Import(TestcontainersConfiguration.class)
class SeparateAccountsTests {

    private static final String JOBS = "/api/v1/jobs";
    private static final String SESSIONS = "/api/v1/sessions";

    /** What an exec takes. The other endpoints do not mind it. */
    private static final String EXEC = "{\"language\": \"shell\", \"code\": \"ls\"}";

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private ApiKeys keys;

    @Autowired
    private WorkerRepository workers;

    @Autowired
    private RequestMappingHandlerMapping requestMappingHandlerMapping;

    @Autowired
    private JsonMapper json;

    private FakeWorker worker;

    /** Two keys of one account, and one of another. */
    private String claudeCode;
    private String agent2;
    private String friend;

    @BeforeEach
    void makeTwoAccounts() {
        worker = new FakeWorker();
        workers.register("w1", worker.url(), FakeWorker.KEY, 1000, 1_000_000, NetworkLevel.OFF, Instant.now());
        // New ones each time, so that no test sees another's jobs.
        String account = "account-" + UUID.randomUUID();
        claudeCode = keys.create(account, "claude-code");
        agent2 = keys.create(account, "agent-2");
        friend = keys.create("friend-" + UUID.randomUUID(), "claude-code");
    }

    @AfterEach
    void stopTheWorker() {
        worker.close();
    }

    // ---- one account --------------------------------------------------------------------------

    @Test
    void theAgentsOfAnAccountSeeAndUseWhatTheOthersStarted() throws Exception {
        String job = submittedJob(claudeCode);
        String session = startedSession(claudeCode);

        assertThat(read(get(agent2, JOBS + "/" + job), "$.createdBy")).isEqualTo("claude-code");
        assertThat(read(get(agent2, JOBS), "$.jobs[0].createdBy")).isEqualTo("claude-code");
        assertThat(read(get(agent2, SESSIONS + "/" + session), "$.createdBy")).isEqualTo("claude-code");

        assertThat(send(agent2, "POST", SESSIONS + "/" + session + "/exec", EXEC).statusCode()).isEqualTo(200);
        assertThat(send(agent2, "POST", JOBS + "/" + job + "/cancel", "").statusCode()).isEqualTo(202);
        assertThat(read(get(claudeCode, JOBS + "/" + job), "$.status")).isEqualTo("CANCELLED");
    }

    @Test
    void whatAnAgentStartsWithAToolBelongsToItsAccountToo() throws Exception {
        startedSessionWithTheTool(agent2);

        String list = call(claudeCode, "list_sessions", Map.of()).text();
        assertThat(read(list, "$.sessions[0].createdBy")).isEqualTo("agent-2");
        String session = read(list, "$.sessions[0].sessionId");
        ToolAnswer run = call(claudeCode, "run_in_session",
                Map.of("sessionId", session, "language", "shell", "code", "ls"));
        assertThat(run.isError()).as(run.text()).isFalse();
    }

    // ---- another account ------------------------------------------------------------------------

    @Test
    void everyEndpointAnswersAnotherAccountAsForAnIdThatDoesNotExist() throws Exception {
        String job = submittedJob(claudeCode);
        String session = startedSession(claudeCode);
        int askedOfTheWorker = worker.received().size();
        List<Endpoint> endpoints =
                Endpoint.ofTheApi(requestMappingHandlerMapping).stream().filter(Endpoint::takesAnId).toList();
        assertThat(endpoints)
                .contains(new Endpoint("POST", JOBS + "/{id}/cancel"), new Endpoint("DELETE", SESSIONS + "/{id}"))
                .hasSizeGreaterThanOrEqualTo(9);

        for (Endpoint endpoint : endpoints) {
            String id = switch (endpoint.pattern()) {
                case String pattern when pattern.startsWith(JOBS) -> job;
                case String pattern when pattern.startsWith(SESSIONS) -> session;
                default -> fail("Make one with claudeCode for this test to ask for: " + endpoint);
            };
            String unknown = UUID.randomUUID().toString();

            HttpResponse<String> answer = send(friend, endpoint.method(), endpoint.path(id), EXEC);
            HttpResponse<String> forUnknown = send(friend, endpoint.method(), endpoint.path(unknown), EXEC);

            assertThat(answer.statusCode()).as(endpoint.toString()).isEqualTo(404);
            assertThat(answer.body()).as(endpoint.toString()).contains(id);
            assertThat(answer.body().replace(id, unknown)).as(endpoint.toString()).isEqualTo(forUnknown.body());
        }

        assertUntouched(job, session, askedOfTheWorker);
    }

    @Test
    void everyToolAnswersAnotherAccountAsForAnIdThatDoesNotExist() throws Exception {
        String job = submittedJob(claudeCode);
        String session = startedSession(claudeCode);
        int askedOfTheWorker = worker.received().size();
        Map<String, String> ids = Map.of("jobId", job, "sessionId", session);
        Map<String, String> others = Map.of("language", "shell", "code", "ls", "path", "a.txt");
        List<String> checked = new ArrayList<>();

        for (Map<String, Object> tool : tools()) {
            String name = (String) tool.get("name");
            List<String> required =
                    JsonPath.<Map<String, List<String>>>read(tool, "$.inputSchema").getOrDefault("required", List.of());
            for (String idArgument : idArguments(tool)) {
                String unknown = UUID.randomUUID().toString();
                Map<String, Object> call = new HashMap<>();
                required.forEach(argument -> call.put(argument, others.get(argument)));

                call.put(idArgument, ids.get(idArgument));
                ToolAnswer answer = call(friend, name, call);
                call.put(idArgument, unknown);
                ToolAnswer forUnknown = call(friend, name, call);

                assertThat(answer.isError()).as(name).isTrue();
                assertThat(answer.text()).as(name).contains(ids.get(idArgument));
                assertThat(answer.text().replace(ids.get(idArgument), unknown)).as(name).isEqualTo(forUnknown.text());
                checked.add(name);
            }
        }

        assertThat(checked).contains("get_job", "run_in_session", "end_session", "list_files", "get_file");
        assertUntouched(job, session, askedOfTheWorker);
    }

    @Test
    void theJobListHasOnlyTheAccountsOwnJobs() throws Exception {
        String first = submittedJob(claudeCode);
        String friends = submittedJob(friend);
        String second = submittedJob(agent2);

        for (String filter : List.of("", "?status=QUEUED")) {
            String mine = get(claudeCode, JOBS + filter);
            assertThat(JsonPath.<List<String>>read(mine, "$.jobs[*].id")).containsExactly(second, first);
            assertThat(JsonPath.<Integer>read(mine, "$.totalJobs")).isEqualTo(2);

            String theirs = get(friend, JOBS + filter);
            assertThat(JsonPath.<List<String>>read(theirs, "$.jobs[*].id")).containsExactly(friends);
            assertThat(JsonPath.<Integer>read(theirs, "$.totalJobs")).isEqualTo(1);
        }
    }

    @Test
    void whatAnAccountStartsChangesNothingInWhatAnotherCanList() throws Exception {
        Map<String, String> before = everyList(friend);

        String job = submittedJob(claudeCode);
        String session = startedSession(claudeCode);

        assertThat(everyList(friend)).isEqualTo(before);
        Map<String, String> mine = everyList(agent2);
        assertThat(mine.get(JOBS)).contains(job);
        assertThat(mine.get("list_jobs")).contains(job);
        assertThat(mine.get(SESSIONS)).contains(session);
        assertThat(mine.get("list_sessions")).contains(session);
    }

    /** A tool asks its thread who is calling, so two calls must never share one. */
    @Test
    void agentsOfTwoAccountsThatCallAtTheSameTimeAreNotMixedUp() throws Exception {
        List<Future<String>> mine = new ArrayList<>();
        List<Future<String>> theirs = new ArrayList<>();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 20; i++) {
                mine.add(threads.submit(() -> startedSessionWithTheTool(claudeCode)));
                theirs.add(threads.submit(() -> startedSessionWithTheTool(friend)));
            }
        }

        for (Future<String> session : mine) {
            assertThat(send(agent2, "GET", SESSIONS + "/" + session.get(), "").statusCode()).isEqualTo(200);
        }
        for (Future<String> session : theirs) {
            assertThat(send(agent2, "GET", SESSIONS + "/" + session.get(), "").statusCode()).isEqualTo(404);
        }
    }

    // ---- helpers ------------------------------------------------------------------------------

    private void assertUntouched(String job, String session, int askedOfTheWorker) throws Exception {
        assertThat(worker.received()).hasSize(askedOfTheWorker);
        assertThat(read(get(claudeCode, JOBS + "/" + job), "$.status")).isEqualTo("QUEUED");
        assertThat(read(get(claudeCode, SESSIONS + "/" + session), "$.status")).isEqualTo("ACTIVE");
    }

    /** The answers of every endpoint and tool that only reads and asks for no id. */
    private Map<String, String> everyList(String key) throws Exception {
        Map<String, String> answers = new HashMap<>();
        for (Endpoint endpoint : Endpoint.ofTheApi(requestMappingHandlerMapping)) {
            if (endpoint.method().equals("GET") && endpoint.pattern().startsWith("/api/") && !endpoint.takesAnId()) {
                answers.put(endpoint.pattern(), get(key, endpoint.pattern()));
            }
        }
        for (Map<String, Object> tool : tools()) {
            boolean onlyReads = JsonPath.read(tool, "$.annotations.readOnlyHint");
            if (onlyReads && idArguments(tool).isEmpty()) {
                String name = (String) tool.get("name");
                answers.put(name, call(key, name, Map.of()).text());
            }
        }
        return answers;
    }

    private List<Map<String, Object>> tools() throws Exception {
        return JsonPath.read(rpc(friend, "tools/list", Map.of()), "$.result.tools[*]");
    }

    private static List<String> idArguments(Map<String, Object> tool) {
        return JsonPath.<Map<String, Object>>read(tool, "$.inputSchema.properties").keySet().stream()
                .filter(argument -> argument.endsWith("Id"))
                .toList();
    }

    /** No worker takes it, so it stays QUEUED. */
    private String submittedJob(String key) throws Exception {
        HttpResponse<String> answer = send(key, "POST", JOBS, "{\"language\": \"python\", \"code\": \"print(1)\"}");
        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(202);
        return read(answer.body(), "$.id");
    }

    private String startedSession(String key) throws Exception {
        HttpResponse<String> answer = send(key, "POST", SESSIONS, "{\"environment\": \"python\"}");
        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(201);
        return read(answer.body(), "$.id");
    }

    private String startedSessionWithTheTool(String key) throws Exception {
        ToolAnswer answer = call(key, "start_session", Map.of());
        assertThat(answer.isError()).as(answer.text()).isFalse();
        return read(answer.text(), "$.sessionId");
    }

    private String get(String key, String path) throws Exception {
        HttpResponse<String> answer = send(key, "GET", path, "");
        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
        return answer.body();
    }

    private ToolAnswer call(String key, String tool, Map<String, Object> arguments) throws Exception {
        String answer = rpc(key, "tools/call", Map.of("name", tool, "arguments", arguments));
        return new ToolAnswer(JsonPath.read(answer, "$.result.isError"), read(answer, "$.result.content[0].text"));
    }

    private String rpc(String key, String method, Map<String, Object> params) throws Exception {
        String body = json.writeValueAsString(Map.of("jsonrpc", "2.0", "id", 1, "method", method, "params", params));
        HttpResponse<String> answer = send(key, "POST", "/mcp", body);
        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(200);
        return answer.body();
    }

    private HttpResponse<String> send(String key, String method, String path, String body)
            throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .method(method, body.isEmpty() ? BodyPublishers.noBody() : BodyPublishers.ofString(body))
                .build();
        return http.send(request, BodyHandlers.ofString());
    }

    private static String read(String body, String path) {
        return JsonPath.read(body, path);
    }

    private record ToolAnswer(boolean isError, String text) {
    }
}
