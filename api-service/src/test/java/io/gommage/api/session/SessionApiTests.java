package io.gommage.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.awaitility.Awaitility.await;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import io.gommage.jobstore.WorkerRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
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
 * The public session endpoints against a real PostgreSQL, with fake workers: small HTTP servers
 * inside the test that answer the way a worker's internal port does and record what they were
 * sent. Each one has a row in the workers table, the way a real worker registers. Running real
 * sessions is covered by the worker's own tests.
 *
 * <p>The lost-worker check runs every second here, so a test can wait for it.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "gommage.workers.lost-check-every=1s")
class SessionApiTests {

    private static final String SESSIONS = "/api/v1/sessions";
    private static final String CONTAINER = "fake-container";
    private static final String PYTHON = "{\"environment\": \"python\"}";
    private static final String SHELL = "{\"language\": \"shell\", \"code\": \"ls\"}";
    private static final String SUCCEEDED = """
            {"status": "SUCCEEDED", "failureReason": null, "exitCode": 0, "stdout": "", "stderr": "",
             "outputTruncated": false, "durationMs": 5}""";

    @Autowired
    private MockMvcTester mvc;

    @Autowired
    private SessionRepository sessions;

    @Autowired
    private WorkerRepository workers;

    @Autowired
    private JsonMapper json;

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
    void createPlacesTheSessionOnTheLiveWorkerWithTheFewestSessions() {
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
        assertThat(row.getContainerId()).isEqualTo(CONTAINER);

        // Only the chosen worker was asked, with the session's id and the default limits.
        assertThat(busy.received()).isEmpty();
        assertThat(stale.received()).isEmpty();
        assertThat(full.received()).isEmpty();
        assertThat(idle.received()).hasSize(1);
        assertThat(idle.received().getFirst().path()).isEqualTo("/internal/sessions");
        assertSameJson(idle.received().getFirst().body(), new StartSessionRequest(id, "python", 500, 512, 600, 3600));
    }

    @Test
    void createAnswersWithTheSessionAndTheLimitsItAskedFor() {
        worker("w1", 8);

        MvcTestResult result = create("""
                {"environment": "python", "limits": {"memoryMb": 256, "idleTimeoutSec": 60}}""");

        assertThat(result).hasStatus(HttpStatus.CREATED);
        String body = bodyOf(result);
        assertThat((String) JsonPath.read(body, "$.status")).isEqualTo("ACTIVE");
        assertThat((String) JsonPath.read(body, "$.environment")).isEqualTo("python");
        assertThat(json.readTree(body).get("limits")).isEqualTo(json.readTree("""
                {"cpuMillicores": 500, "memoryMb": 256, "idleTimeoutSec": 60, "maxLifetimeSec": 3600}"""));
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
        "{\"environment\": \"python\", \"limits\": {\"cpuMillicores\": 2001}}",
        "{\"environment\": \"python\", \"limits\": {\"memoryMb\": 1025}}",
        "{\"environment\": \"python\", \"limits\": {\"idleTimeoutSec\": 601}}",
        "{\"environment\": \"python\", \"limits\": {\"maxLifetimeSec\": 3601}}",
        "{\"environment\": \"python\", \"limits\": {\"memoryMb\": 0}}",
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
        MvcTestResult result = create("{\"limits\": {\"memoryMb\": 0}}");

        assertThat(result).hasStatus(HttpStatus.BAD_REQUEST);
        assertThat(result).bodyJson().extractingPath("$.errors.environment").isNotNull();
        assertThat(result).bodyJson().extractingPath("$.errors['limits.memoryMb']").isNotNull();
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
        assertThat(mvc.get().uri(SESSIONS + "/not-a-uuid").exchange()).hasStatus(HttpStatus.BAD_REQUEST);
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** A fake worker with a fresh heartbeat. */
    private FakeWorker worker(String id, int maxSessions) {
        return workerSeenAt(id, maxSessions, Instant.now());
    }

    /** A fake worker whose last heartbeat is a minute old, so it counts as gone. */
    private FakeWorker staleWorker(String id) {
        return workerSeenAt(id, 8, Instant.now().minusSeconds(60));
    }

    private FakeWorker workerSeenAt(String id, int maxSessions, Instant lastSeen) {
        FakeWorker fake = new FakeWorker();
        fakes.add(fake);
        workers.register(id, fake.url(), maxSessions, lastSeen);
        return fake;
    }

    /** A session row on the worker, as if it were starting there, so it takes a place. */
    private void holdSessionOn(String workerId) {
        sessions.save(new Session("python", 500, 512, 600, 3600, workerId));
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

    /** One request a fake worker was sent. */
    record Received(String method, String path, String body) {
    }

    /** What a fake worker answers with. A null body is an empty answer. */
    record Answer(int status, String body) {
    }

    /**
     * A worker's internal port, faked with the JDK's HTTP server. Records every request. Answers a
     * start with a container id, a delete with 204, and an exec with a SUCCEEDED result, unless the
     * test sets another answer.
     */
    private static final class FakeWorker implements AutoCloseable {

        private final HttpServer server;
        private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
        private final List<Received> received = new CopyOnWriteArrayList<>();
        private boolean stopped;

        volatile Answer startAnswer = new Answer(201, "{\"containerId\": \"" + CONTAINER + "\"}");
        volatile Answer execAnswer = new Answer(200, SUCCEEDED);

        FakeWorker() {
            try {
                server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            server.createContext("/", this::answer);
            server.setExecutor(threads);
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        List<Received> received() {
            return received;
        }

        private void answer(HttpExchange exchange) throws IOException {
            try {
                String method = exchange.getRequestMethod();
                String path = exchange.getRequestURI().getPath();
                received.add(new Received(
                        method, path, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                Answer answer = switch (method) {
                    case "DELETE" -> new Answer(204, null);
                    case "POST" -> path.endsWith("/exec") ? execAnswer : startAnswer;
                    default -> new Answer(405, null);
                };
                if (answer.body() == null) {
                    exchange.sendResponseHeaders(answer.status(), -1);
                    return;
                }
                byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders()
                        .set("Content-Type", answer.status() < 300 ? "application/json" : "application/problem+json");
                exchange.sendResponseHeaders(answer.status(), body.length);
                exchange.getResponseBody().write(body);
            } finally {
                exchange.close();
            }
        }

        @Override
        public synchronized void close() {
            if (!stopped) {
                stopped = true;
                server.stop(0);
                threads.close();
            }
        }
    }
}
