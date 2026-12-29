package io.gommage.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.awaitility.Awaitility.await;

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
import io.gommage.common.session.StartSessionRequest;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import io.gommage.jobstore.WorkerRepository;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sessions are placed on {@link FakeWorker}s. The lost-worker check runs every second here, so a
 * test can wait for it. An upload may be at most 1 MB. Besides python, with no network, there is
 * python-pip with an allowlist and web with the public internet.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = {
    "gommage.workers.lost-check-every=1s",
    "gommage.sessions.max-file-mb=1",
    "gommage.sessions.environments.python-pip.languages=python,shell",
    "gommage.sessions.environments.python-pip.network=allowlist",
    "gommage.sessions.environments.python-pip.allowed-hosts=PyPI.org,files.pythonhosted.org",
    "gommage.sessions.environments.web.languages=python",
    "gommage.sessions.environments.web.network=public",
})
class SessionApiTests {

    private static final String SESSIONS = "/api/v1/sessions";
    private static final String PYTHON = "{\"environment\": \"python\"}";
    private static final String PYTHON_PIP = "{\"environment\": \"python-pip\"}";
    private static final List<String> PIP_HOSTS = List.of("pypi.org", "files.pythonhosted.org");
    private static final String SHELL = "{\"language\": \"shell\", \"code\": \"ls\"}";

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private TestKey testKey;

    @Autowired
    private SessionRepository sessions;

    @Autowired
    private WorkerRepository workers;

    @Autowired
    private JsonMapper json;

    @Autowired
    private SessionService sessionService;

    private final List<FakeWorker> fakes = new ArrayList<>();

    @BeforeEach
    void startEmpty() {
        sessions.deleteAll();
        workers.deleteAll();
    }

    @AfterEach
    void stopTheFakeWorkers() {
        fakes.forEach(FakeWorker::close);
    }

    // ---- creating ---------------------------------------------------------------------------

    @Test
    void createPlacesTheSessionOnTheLiveWorkerWithTheMostMemoryLeft() {
        FakeWorker busy = worker("busy", 8);
        FakeWorker idle = worker("idle", 8);
        FakeWorker stale = staleWorker("stale");
        FakeWorker full = worker("full", 1);
        holdSessionOn("busy");
        holdSessionOn("full");

        MvcTestResult result = create(PYTHON);

        assertThat(result).hasStatus(HttpStatus.CREATED);
        UUID id = idOf(result);
        assertThat(result.getResponse().getHeader("Location")).isEqualTo(SESSIONS + "/" + id);
        Session row = sessions.findById(id).orElseThrow();
        assertThat(row.getWorkerId()).isEqualTo("idle");
        assertThat(row.getStatus()).isEqualTo(SessionStatus.ACTIVE);
        assertThat(row.getContainerId()).isEqualTo(FakeWorker.CONTAINER);

        // Only the chosen worker was asked, with the session's id, the default size's numbers and the
        // default times.
        assertThat(busy.received()).isEmpty();
        assertThat(stale.received()).isEmpty();
        assertThat(full.received()).isEmpty();
        assertThat(idle.received()).hasSize(1);
        assertThat(idle.received().getFirst().path()).isEqualTo("/internal/sessions");
        assertSameJson(
                idle.received().getFirst().body(),
                new StartSessionRequest(id, "python", NetworkLevel.OFF, List.of(), 500, 512, 256, 64, 600, 3600));
    }

    @Test
    void createAnswersWithTheSessionItsSizeAndItsLimits() {
        FakeWorker fake = worker("w1", 8);

        MvcTestResult result = create("""
                {"environment": "python", "size": "medium", "limits": {"idleTimeoutSec": 60}}""");

        assertThat(result).hasStatus(HttpStatus.CREATED);
        String body = bodyOf(result);
        assertThat((String) JsonPath.read(body, "$.status")).isEqualTo("ACTIVE");
        assertThat((String) JsonPath.read(body, "$.environment")).isEqualTo("python");
        assertThat((String) JsonPath.read(body, "$.network")).isEqualTo("OFF");
        assertThat((List<?>) JsonPath.read(body, "$.allowedHosts")).isEmpty();
        assertThat((String) JsonPath.read(body, "$.size")).isEqualTo("medium");
        assertThat(json.readTree(body).get("limits")).isEqualTo(json.readTree("""
                {"cpuMillicores": 1000, "memoryMb": 1024, "workspaceMb": 512, "processes": 128,
                 "idleTimeoutSec": 60, "maxLifetimeSec": 3600}"""));
        assertSameJson(
                fake.received().getFirst().body(),
                new StartSessionRequest(
                        idOf(result), "python", NetworkLevel.OFF, List.of(), 1000, 1024, 512, 128, 60, 3600));
        Instant createdAt = Instant.parse(JsonPath.read(body, "$.createdAt"));
        assertThat(Instant.parse(JsonPath.<String>read(body, "$.expiresAt"))).isEqualTo(createdAt.plusSeconds(3600));
        assertThat((Object) JsonPath.read(body, "$.lastUsedAt")).isNotNull();
        assertThat((Object) JsonPath.read(body, "$.endReason")).isNull();
    }

    @Test
    void withNoLiveWorkerWithRoomCreateIs503() {
        staleWorker("stale");
        worker("full", 1);
        holdSessionOn("full");

        assertThat(create(PYTHON)).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        // Only the one already held.
        assertThat(sessions.count()).isEqualTo(1);
    }

    @Test
    void aWorkerWithMoreSessionsIsPickedWhenItHasMoreMemoryLeft() {
        FakeWorker roomy = worker("roomy", 8, 8000);
        FakeWorker tight = worker("tight", 8, 2000);
        holdSessionOn("roomy");

        assertThat(create(PYTHON)).hasStatus(HttpStatus.CREATED);

        assertThat(roomy.received()).hasSize(1);
        assertThat(tight.received()).isEmpty();
    }

    @Test
    void withNoWorkerThatHasTheMemoryForTheSizeCreateIs503() {
        FakeWorker tight = worker("tight", 8, 2000);
        holdSessionOn("tight");

        // 768 MB are used, and a medium session needs 1536 MB more: a place is left, but not the memory.
        MvcTestResult result = create("{\"environment\": \"python\", \"size\": \"medium\"}");

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.detail")
                .isEqualTo("No worker has room for a medium session (1536 MB) right now. Try again shortly.");
        assertThat(tight.received()).isEmpty();
        // A small one still fits: 768 MB more makes 1536 of 2000.
        assertThat(create(PYTHON)).hasStatus(HttpStatus.CREATED);
    }

    @Test
    void anAllowlistSessionGoesOnlyToAWorkerThatGivesItAndTakesItsHostsAlong() {
        FakeWorker plain = worker("plain", 8, 100_000, NetworkLevel.OFF);
        FakeWorker netted = worker("netted", 8, 10_000, NetworkLevel.ALLOWLIST);

        MvcTestResult result = create(PYTHON_PIP);

        assertThat(result).hasStatus(HttpStatus.CREATED);
        UUID id = idOf(result);
        String body = bodyOf(result);
        assertThat((String) JsonPath.read(body, "$.network")).isEqualTo("ALLOWLIST");
        assertThat((List<?>) JsonPath.read(body, "$.allowedHosts")).isEqualTo(PIP_HOSTS);
        assertThat(plain.received()).isEmpty();
        assertSameJson(
                netted.received().getFirst().body(),
                new StartSessionRequest(id, "python-pip", NetworkLevel.ALLOWLIST, PIP_HOSTS, 500, 512, 256, 64, 600, 3600));
        Session row = sessions.findById(id).orElseThrow();
        assertThat(row.getNetwork()).isEqualTo(NetworkLevel.ALLOWLIST);
        assertThat(row.getAllowedHosts()).isEqualTo(PIP_HOSTS);
    }

    @Test
    void aWorkerThatGivesThePublicInternetAlsoTakesAllowlistSessions() {
        FakeWorker open = worker("open", 8, 10_000, NetworkLevel.PUBLIC);

        assertThat(create(PYTHON_PIP)).hasStatus(HttpStatus.CREATED);
        assertThat(create("{\"environment\": \"web\"}")).hasStatus(HttpStatus.CREATED);
        assertThat(create(PYTHON)).hasStatus(HttpStatus.CREATED);

        assertThat(open.received()).hasSize(3);
    }

    @Test
    void withNoWorkerThatGivesTheNetworkCreateIs503SayingSo() {
        FakeWorker plain = worker("plain", 8, 100_000, NetworkLevel.OFF);
        FakeWorker netted = worker("netted", 8, 100_000, NetworkLevel.ALLOWLIST);
        staleWorker("stale-open", NetworkLevel.PUBLIC);

        MvcTestResult result = create("{\"environment\": \"web\"}");

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.detail")
                .isEqualTo("No worker can give a web session network access right now. Try again shortly.");
        assertThat(plain.received()).isEmpty();
        assertThat(netted.received()).isEmpty();
        assertThat(sessions.count()).isZero();
    }

    @Test
    void aFullWorkerThatGivesTheNetworkIsAWaitForRoom() {
        worker("plain", 8, 100_000, NetworkLevel.OFF);
        worker("netted", 1, 100_000, NetworkLevel.ALLOWLIST);
        holdSessionOn("netted");

        MvcTestResult result = create(PYTHON_PIP);

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result).bodyJson().extractingPath("$.detail")
                .isEqualTo("No worker has room for a small session (768 MB) right now. Try again shortly.");
    }

    @Test
    void aWorkerThatCannotStartTheSessionGives503AndEndsItAsStartFailed() {
        FakeWorker broken = worker("broken", 8);
        broken.startAnswer = new Answer(500, "{\"status\": 500, \"detail\": \"Session could not be started\"}");

        MvcTestResult result = create(PYTHON);

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(bodyOf(result)).doesNotContain(broken.url());
        Session row = sessions.findAll().getFirst();
        assertThat(row.getStatus()).isEqualTo(SessionStatus.ENDED);
        assertThat(row.getEndReason()).isEqualTo(SessionEndReason.START_FAILED);
        // In case the container started after all, the worker is told to remove it.
        assertThat(broken.received())
                .extracting(Received::method, Received::path)
                .containsExactly(
                        tuple("POST", "/internal/sessions"), tuple("DELETE", "/internal/sessions/" + row.getId()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{}",
        "{\"environment\": \" \"}",
        "{\"environment\": \"ruby\"}",
        "{\"environment\": \"python\", \"size\": \"huge\"}",
        "{\"environment\": \"python\", \"size\": \"\"}",
        "{\"environment\": \"python\", \"limits\": {\"idleTimeoutSec\": 601}}",
        "{\"environment\": \"python\", \"limits\": {\"maxLifetimeSec\": 3601}}",
        "{\"environment\": \"python\", \"limits\": {\"idleTimeoutSec\": 0}}",
        "{\"environment\": ",
    })
    void createRejectsAnInvalidRequest(String body) {
        FakeWorker fake = worker("w1", 8);

        assertThat(create(body)).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(sessions.count()).isZero();
        assertThat(fake.received()).isEmpty();
    }

    @Test
    void aValidationErrorNamesTheField() {
        MvcTestResult result = create("{\"limits\": {\"idleTimeoutSec\": 0}}");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors.environment").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.errors['limits.idleTimeoutSec']").isNotNull();
    }

    @Test
    void anUnknownSizeIsRefusedWithTheSizesThereAre() {
        worker("w1", 8);

        MvcTestResult result = create("{\"environment\": \"python\", \"size\": \"huge\"}");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.detail")
                .isEqualTo("Unknown size 'huge'. Available: [small, medium, large]");
    }

    @Test
    void theSizesAreListedInTheirOrderWithTheDefault() {
        MvcTestResult result = mvc.get().uri(SESSIONS + "/sizes").exchange();

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(json.readTree(bodyOf(result))).isEqualTo(json.readTree("""
                {"defaultSize": "small",
                 "sizes": [
                   {"name": "small", "cpuMillicores": 500, "memoryMb": 512, "workspaceMb": 256, "processes": 64},
                   {"name": "medium", "cpuMillicores": 1000, "memoryMb": 1024, "workspaceMb": 512, "processes": 128},
                   {"name": "large", "cpuMillicores": 2000, "memoryMb": 2048, "workspaceMb": 1024, "processes": 256}]}"""));
    }

    @Test
    void theEnvironmentsAreListedByNameWithWhatEachMayReach() {
        MvcTestResult result = mvc.get().uri(SESSIONS + "/environments").exchange();

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(json.readTree(bodyOf(result))).isEqualTo(json.readTree("""
                [{"name": "python", "languages": ["python", "shell"], "network": "OFF", "allowedHosts": []},
                 {"name": "python-pip", "languages": ["python", "shell"], "network": "ALLOWLIST",
                  "allowedHosts": ["pypi.org", "files.pythonhosted.org"]},
                 {"name": "web", "languages": ["python"], "network": "PUBLIC", "allowedHosts": []}]"""));
    }

    // ---- execs ------------------------------------------------------------------------------

    @Test
    void anExecIsSentToTheSessionsWorkerAndItsResultComesBackUnchanged() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        String result = """
                {"status": "FAILED", "failureReason": "NON_ZERO_EXIT", "exitCode": 3, "stdout": "hi\\n",
                 "stderr": "oops\\n", "outputTruncated": false, "durationMs": 41}""";
        fake.execAnswer = new Answer(200, result);

        MvcTestResult response = exec(id, "{\"language\": \"shell\", \"code\": \"echo hi\", \"stdin\": \"in\"}");

        assertThat(response).hasStatus(HttpStatus.OK);
        assertThat(json.readTree(bodyOf(response))).isEqualTo(json.readTree(result));
        Received sent = fake.received().getLast();
        assertThat(sent.method()).isEqualTo("POST");
        assertThat(sent.path()).isEqualTo("/internal/sessions/" + id + "/exec");
        // The default time limit, since the request named none.
        assertSameJson(sent.body(), new ExecRequest("shell", "echo hi", "in", 10));
    }

    @Test
    void theWorkersRefusalsArePassedOn() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();

        fake.execAnswer = new Answer(429, """
                {"status": 429, "detail": "Session already has an exec running and 4 waiting. Try again later."}""");
        MvcTestResult busy = exec(id, SHELL);
        assertThat(busy).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(busy).bodyJson().extractingPath("$.detail").asString().contains("4 waiting");

        // The worker ended the session and has not written that down yet: its reason is used.
        fake.execAnswer = new Answer(409, """
                {"status": 409, "detail": "Session has ended: CRASHED", "endReason": "CRASHED"}""");
        MvcTestResult ended = exec(id, SHELL);
        assertThat(ended).hasStatus(HttpStatus.CONFLICT);
        assertThat(ended).bodyJson().extractingPath("$.endReason").isEqualTo("CRASHED");
    }

    @Test
    void aWorkerThatNoLongerHoldsTheSessionEndsItAsWorkerLost() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        // What a worker that has started again since answers.
        fake.execAnswer = new Answer(404, "{\"status\": 404, \"detail\": \"Session is not held by this worker\"}");

        MvcTestResult result = exec(id, SHELL);

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.endReason").isEqualTo("WORKER_LOST");
        assertThat(sessions.findById(id).orElseThrow().getEndReason()).isEqualTo(SessionEndReason.WORKER_LOST);
    }

    /** A worker that starts again has a new key, and opens its port a moment before its row says so. */
    @Test
    void aWorkerThatRefusesItsOldKeyIsAskedWithTheNewOneNextTime() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        workers.register("w1", fake.url(), "its-old-key", 8, 100_000, NetworkLevel.OFF, Instant.now());

        assertThat(exec(id, SHELL)).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);

        workers.register("w1", fake.url(), FakeWorker.KEY, 8, 100_000, NetworkLevel.OFF, Instant.now());
        assertThat(exec(id, SHELL)).hasStatusOk();
    }

    @Test
    void aWorkerThatCannotBeReachedGives503AndLeavesTheSessionAsItWas() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        fake.close();

        MvcTestResult result = exec(id, SHELL);

        assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(bodyOf(result)).doesNotContain(fake.url());
        assertThat(sessions.findById(id).orElseThrow().getStatus()).isEqualTo(SessionStatus.ACTIVE);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"code\": \"ls\"}",
        "{\"language\": \"shell\"}",
        "{\"language\": \"shell\", \"code\": \" \"}",
        "{\"language\": \"ruby\", \"code\": \"puts 1\"}",
        "{\"language\": \"shell\", \"code\": \"ls\", \"timeoutSec\": 61}",
        "{\"language\": \"shell\", \"code\": \"ls\", \"timeoutSec\": 0}",
        "{\"language\": \"shell\", \"code\": ",
    })
    void execRejectsAnInvalidRequest(String body) {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();

        assertThat(exec(id, body)).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(fake.received()).extracting(Received::method).containsExactly("POST");
    }

    @Test
    void execRejectsCodeOverTheSizeLimit() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();

        MvcTestResult result = exec(id, json.writeValueAsString(new SessionExecRequest("shell", "#".repeat(65537), null, null)));

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(fake.received()).hasSize(1);
    }

    // ---- ending -----------------------------------------------------------------------------

    @Test
    void anEndedSessionGives409WithItsReasonAndItsWorkerIsNotAsked() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        sessions.end(id, SessionEndReason.IDLE_TIMEOUT, Instant.now());

        MvcTestResult result = exec(id, SHELL);

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.endReason").isEqualTo("IDLE_TIMEOUT");
        assertThat(fake.received()).hasSize(1);
        String session = bodyOf(get(id));
        assertThat((String) JsonPath.read(session, "$.status")).isEqualTo("ENDED");
        assertThat((String) JsonPath.read(session, "$.endReason")).isEqualTo("IDLE_TIMEOUT");
        assertThat((Object) JsonPath.read(session, "$.endedAt")).isNotNull();
    }

    @Test
    void aSessionWhoseWorkerFellSilentEndsAsWorkerLost() {
        FakeWorker fake = worker("w1", 8);
        UUID first = createdSession();
        UUID second = createdSession();
        // A worker that died: its last heartbeat is older than gommage.workers.gone-after.
        workers.heartbeat("w1", Instant.now().minusSeconds(20));

        MvcTestResult result = exec(first, SHELL);

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.endReason").isEqualTo("WORKER_LOST");
        assertThat(fake.received()).extracting(Received::path).noneMatch(path -> path.endsWith("/exec"));
        // The check ends its other sessions too, without anyone asking for them.
        await().atMost(Duration.ofSeconds(5))
                .until(() -> sessions.findById(second).orElseThrow().getStatus() == SessionStatus.ENDED);
        assertThat(sessions.findById(second).orElseThrow().getEndReason()).isEqualTo(SessionEndReason.WORKER_LOST);
    }

    @Test
    void listReturnsSessionsNewestFirstInPages() {
        worker("w1", 8);
        UUID first = createdSession();
        UUID second = createdSession();
        UUID third = createdSession();

        MvcTestResult pageOne = mvc.get().uri(SESSIONS + "?size=2").exchange();
        assertThat(pageOne).hasStatusOk();
        assertThat(pageOne).bodyJson().extractingPath("$.sessions[*].id").asArray()
                .containsExactly(third.toString(), second.toString());
        assertThat(pageOne).bodyJson().extractingPath("$.totalSessions").isEqualTo(3);
        assertThat(pageOne).bodyJson().extractingPath("$.totalPages").isEqualTo(2);
        // Each one whole.
        assertThat(json.readTree(bodyOf(pageOne)).at("/sessions/0")).isEqualTo(json.readTree(bodyOf(get(third))));

        assertThat(mvc.get().uri(SESSIONS + "?size=2&page=1"))
                .bodyJson().extractingPath("$.sessions[*].id").asArray().containsExactly(first.toString());
    }

    @Test
    void listFiltersByStatus() {
        worker("w1", 8);
        String active = createdSession().toString();
        String ended = createdSession().toString();
        delete(UUID.fromString(ended));

        assertThat(mvc.get().uri(SESSIONS + "?status=ACTIVE"))
                .bodyJson().extractingPath("$.sessions[*].id").asArray().containsExactly(active);
        assertThat(mvc.get().uri(SESSIONS + "?status=ENDED"))
                .bodyJson().extractingPath("$.sessions[*].id").asArray().containsExactly(ended);
        assertThat(mvc.get().uri(SESSIONS + "?status=STARTING"))
                .bodyJson().extractingPath("$.sessions").asArray().isEmpty();
        // An empty status means no filter, as in the job list.
        assertThat(mvc.get().uri(SESSIONS + "?status="))
                .bodyJson().extractingPath("$.sessions[*].id").asArray().containsExactly(ended, active);
    }

    @ParameterizedTest
    @ValueSource(strings = {"?status=BOGUS", "?page=-1", "?page=2147483647", "?size=0", "?size=101"})
    void listRejectsInvalidParameters(String query) {
        assertThat(mvc.get().uri(SESSIONS + query)).hasStatus(HttpStatus.BAD_REQUEST);
    }

    @Test
    void deleteEndsTheSessionAsClosedAndTellsItsWorker() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();

        assertThat(delete(id)).hasStatus(HttpStatus.NO_CONTENT);

        Session row = sessions.findById(id).orElseThrow();
        assertThat(row.getStatus()).isEqualTo(SessionStatus.ENDED);
        assertThat(row.getEndReason()).isEqualTo(SessionEndReason.CLOSED);
        assertThat(fake.received().getLast())
                .extracting(Received::method, Received::path)
                .containsExactly("DELETE", "/internal/sessions/" + id);
        // Deleting again is fine and keeps the first reason. An exec now gets 409.
        assertThat(delete(id)).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(sessions.findById(id).orElseThrow().getEndedAt()).isEqualTo(row.getEndedAt());
        assertThat(exec(id, SHELL)).bodyJson().extractingPath("$.endReason").isEqualTo("CLOSED");
    }

    @Test
    void deleteEndsTheSessionEvenWhenItsWorkerCannotBeReached() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        fake.close();

        assertThat(delete(id)).hasStatus(HttpStatus.NO_CONTENT);
        assertThat(sessions.findById(id).orElseThrow().getEndReason()).isEqualTo(SessionEndReason.CLOSED);
    }

    @Test
    void anUnknownSessionIs404() {
        UUID unknown = UUID.randomUUID();

        assertThat(get(unknown)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(exec(unknown, SHELL)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(delete(unknown)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(listFiles(unknown)).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(download(unknown, "notes.txt")).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(mvc.get().uri(SESSIONS + "/not-a-uuid").exchange()).hasStatus(HttpStatus.BAD_REQUEST);
    }

    // ---- files ------------------------------------------------------------------------------

    @Test
    void theListingComesFromTheSessionsWorker() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        fake.files.put("data/sales.csv", "a,b\n".getBytes(StandardCharsets.UTF_8));

        MvcTestResult result = listFiles(id);

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result).bodyJson().extractingPath("$.files[0].path").isEqualTo("data/sales.csv");
        assertThat(result).bodyJson().extractingPath("$.files[0].size").isEqualTo(4);
        assertThat(result).bodyJson().extractingPath("$.truncated").isEqualTo(false);
        assertThat(fake.received().getLast().path()).isEqualTo("/internal/sessions/" + id + "/files");
    }

    @Test
    void aDownloadComesBackByteForByteAsAnAttachment() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        byte[] png = new byte[100_000];
        new Random(3).nextBytes(png);
        fake.files.put("plots/my plot.png", png);

        MvcTestResult result = download(id, "plots/my%20plot.png");

        assertThat(result).hasStatus(HttpStatus.OK);
        assertThat(result.getResponse().getContentType()).isEqualTo("image/png");
        assertThat(result.getResponse().getContentLengthLong()).isEqualTo(png.length);
        assertThat(result.getResponse().getHeader("Content-Disposition")).isEqualTo("attachment; filename=\"my plot.png\"");
        assertThat(result.getResponse().getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(png);
        assertThat(fake.received().getLast().path()).isEqualTo("/internal/sessions/" + id + "/files/plots/my plot.png");
    }

    @Test
    void anUploadReachesTheWorkerUnchanged() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        byte[] content = new byte[200_000];
        new Random(5).nextBytes(content);

        MvcTestResult result = upload(id, "data/in.bin", MediaType.APPLICATION_OCTET_STREAM, content);

        assertThat(result).hasStatus(HttpStatus.CREATED);
        assertThat(result).bodyJson().extractingPath("$.path").isEqualTo("data/in.bin");
        assertThat(result).bodyJson().extractingPath("$.size").isEqualTo(content.length);
        assertThat(fake.files.get("data/in.bin")).isEqualTo(content);
    }

    @Test
    void anUploadSentWithAFormsContentTypeArrivesAsItWasSent() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        byte[] content = "a=1&b=2".getBytes(StandardCharsets.UTF_8);

        assertThat(upload(id, "notes.txt", MediaType.APPLICATION_FORM_URLENCODED, content)).hasStatus(HttpStatus.CREATED);

        assertThat(fake.files.get("notes.txt")).isEqualTo(content);
    }

    @Test
    void aMissingFileIs404AndTheSessionGoesOn() {
        worker("w1", 8);
        UUID id = createdSession();

        MvcTestResult result = download(id, "nope.txt");

        assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
        assertThat(result).bodyJson().extractingPath("$.detail").isEqualTo("There is no file nope.txt in /workspace");
        assertThat(sessions.findById(id).orElseThrow().getStatus()).isEqualTo(SessionStatus.ACTIVE);
    }

    @Test
    void aWorkerThatNoLongerHoldsTheSessionEndsItAsWorkerLostForFilesToo() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        fake.fileAnswer = new Answer(404, "{\"status\": 404, \"detail\": \"Session is not held by this worker\"}");

        MvcTestResult result = download(id, "notes.txt");

        assertThat(result).hasStatus(HttpStatus.CONFLICT);
        assertThat(result).bodyJson().extractingPath("$.endReason").isEqualTo("WORKER_LOST");
    }

    @ParameterizedTest
    @ValueSource(strings = {"data/../../etc/passwd", "/etc/passwd", "a/./..", ""})
    void aPathThatBreaksTheRulesIs400AndTheWorkerIsNotAsked(String path) {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        int sent = fake.received().size();

        assertThat(download(id, path)).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(upload(id, path, MediaType.APPLICATION_OCTET_STREAM, new byte[] {1})).hasStatus(HttpStatus.BAD_REQUEST);

        assertThat(fake.received()).hasSize(sent);
    }

    @Test
    void anUploadOverTheLimitIs413AndTheWorkerIsNotAsked() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        int sent = fake.received().size();

        MvcTestResult result = upload(id, "big.bin", MediaType.APPLICATION_OCTET_STREAM, new byte[1024 * 1024 + 1]);

        assertThat(result).hasStatus(HttpStatus.CONTENT_TOO_LARGE);
        assertThat(result).bodyJson().extractingPath("$.detail")
                .isEqualTo("The file is larger than 1 MB, the most one upload may be");
        assertThat(fake.received()).hasSize(sent);
    }

    @Test
    void anUploadOfUnknownLengthIsStoppedOnceItPassesTheLimit() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();

        assertThatThrownBy(() -> sessionService.upload(
                        testKey.caller(), id, "big.bin", -1, new ByteArrayInputStream(new byte[1024 * 1024 + 1])))
                .isInstanceOf(UploadTooLargeException.class);

        assertThat(fake.files).doesNotContainKey("big.bin");
    }

    @Test
    void theWorkersRefusalsOfAFileArePassedOn() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        byte[] content = {1, 2, 3};

        fake.fileAnswer = new Answer(413, """
                {"status": 413, "detail": "The file does not fit in the space left in /workspace"}""");
        MvcTestResult full = upload(id, "a.bin", MediaType.APPLICATION_OCTET_STREAM, content);
        assertThat(full).hasStatus(HttpStatus.CONTENT_TOO_LARGE);
        assertThat(full).bodyJson().extractingPath("$.detail").isEqualTo("The file does not fit in the space left in /workspace");

        fake.fileAnswer = new Answer(400, """
                {"status": 400, "detail": "data cannot be written: Is a directory"}""");
        MvcTestResult folder = upload(id, "data", MediaType.APPLICATION_OCTET_STREAM, content);
        assertThat(folder).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(folder).bodyJson().extractingPath("$.detail").isEqualTo("data cannot be written: Is a directory");

        fake.close();
        MvcTestResult unreachable = listFiles(id);
        assertThat(unreachable).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(bodyOf(unreachable)).doesNotContain(fake.url());
        assertThat(sessions.findById(id).orElseThrow().getStatus()).isEqualTo(SessionStatus.ACTIVE);
    }

    @Test
    void theFilesOfAnEndedSessionGive409AndItsWorkerIsNotAsked() {
        FakeWorker fake = worker("w1", 8);
        UUID id = createdSession();
        assertThat(delete(id)).hasStatus(HttpStatus.NO_CONTENT);
        int sent = fake.received().size();

        MvcTestResult listing = listFiles(id);
        assertThat(listing).hasStatus(HttpStatus.CONFLICT);
        assertThat(listing).bodyJson().extractingPath("$.endReason").isEqualTo("CLOSED");
        assertThat(download(id, "notes.txt")).hasStatus(HttpStatus.CONFLICT);
        assertThat(upload(id, "notes.txt", MediaType.APPLICATION_OCTET_STREAM, new byte[] {1}))
                .hasStatus(HttpStatus.CONFLICT);

        assertThat(fake.received()).hasSize(sent);
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** With a fresh heartbeat, and memory for any number of sessions. */
    private FakeWorker worker(String id, int maxSessions) {
        return worker(id, maxSessions, 100_000);
    }

    private FakeWorker worker(String id, int maxSessions, int sessionMemoryMb) {
        return worker(id, maxSessions, sessionMemoryMb, NetworkLevel.OFF);
    }

    private FakeWorker worker(String id, int maxSessions, int sessionMemoryMb, NetworkLevel maxNetwork) {
        return workerSeenAt(id, maxSessions, sessionMemoryMb, maxNetwork, Instant.now());
    }

    /** Its last heartbeat is a minute old, so it counts as gone. */
    private FakeWorker staleWorker(String id) {
        return staleWorker(id, NetworkLevel.OFF);
    }

    private FakeWorker staleWorker(String id, NetworkLevel maxNetwork) {
        return workerSeenAt(id, 8, 100_000, maxNetwork, Instant.now().minusSeconds(60));
    }

    private FakeWorker workerSeenAt(
            String id, int maxSessions, int sessionMemoryMb, NetworkLevel maxNetwork, Instant lastSeen) {
        FakeWorker fake = new FakeWorker();
        fakes.add(fake);
        workers.register(id, fake.url(), FakeWorker.KEY, maxSessions, sessionMemoryMb, maxNetwork, lastSeen);
        return fake;
    }

    /** As if a session were starting there, so it takes a place. */
    private void holdSessionOn(String workerId) {
        Caller owner = testKey.caller();
        sessions.save(new Session(owner.accountId(), owner.keyName(), FilesKeys.newKey(), "python",
                NetworkLevel.OFF, List.of(), "small", 500, 512, 256, 64, 600, 3600, workerId));
    }

    private UUID createdSession() {
        MvcTestResult result = create(PYTHON);
        assertThat(result).hasStatus(HttpStatus.CREATED);
        return idOf(result);
    }

    private MvcTestResult create(String body) {
        return mvc.post().uri(SESSIONS).contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult get(UUID id) {
        return mvc.get().uri(SESSIONS + "/" + id).exchange();
    }

    private MvcTestResult exec(UUID id, String body) {
        return mvc.post().uri(SESSIONS + "/" + id + "/exec").contentType(MediaType.APPLICATION_JSON).content(body).exchange();
    }

    private MvcTestResult delete(UUID id) {
        return mvc.delete().uri(SESSIONS + "/" + id).exchange();
    }

    private MvcTestResult listFiles(UUID id) {
        return mvc.get().uri(SESSIONS + "/" + id + "/files").exchange();
    }

    /** @param path as it goes in the URL, so already encoded */
    private MvcTestResult download(UUID id, String path) {
        return mvc.get().uri(URI.create(SESSIONS + "/" + id + "/files/" + path)).exchange();
    }

    private MvcTestResult upload(UUID id, String path, MediaType type, byte[] content) {
        return mvc.put().uri(URI.create(SESSIONS + "/" + id + "/files/" + path)).contentType(type).content(content).exchange();
    }

    private void assertSameJson(String actual, Object expected) {
        assertThat(json.readTree(actual)).isEqualTo(json.readTree(json.writeValueAsString(expected)));
    }

    private static UUID idOf(MvcTestResult result) {
        return UUID.fromString(JsonPath.read(bodyOf(result), "$.id"));
    }

    private static String bodyOf(MvcTestResult result) {
        try {
            return result.getResponse().getContentAsString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
