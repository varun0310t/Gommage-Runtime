package io.gommage.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.gommage.api.FakeWorker;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.session.NetworkLevel;
import io.gommage.jobstore.SessionRepository;
import io.gommage.jobstore.WorkerRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Over HTTP, as an agent's curl sends it. */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        // The fake worker sends no heartbeats, so the check would end its sessions.
        properties = "gommage.workers.lost-check-every=1h")
@Import(TestcontainersConfiguration.class)
class FilesKeyTests {

    private static final String SESSIONS = "/api/v1/sessions";

    /** All that a files key opens. A new endpoint below /files is open to it too, and belongs here. */
    private static final List<Endpoint> FILES = List.of(
            new Endpoint("GET", SESSIONS + "/{id}/files"),
            new Endpoint("GET", SESSIONS + "/{id}/files/{*path}"),
            new Endpoint("PUT", SESSIONS + "/{id}/files/{*path}"));

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private ApiKeys apiKeys;

    @Autowired
    private SessionRepository sessions;

    @Autowired
    private WorkerRepository workers;

    @Autowired
    private RequestMappingHandlerMapping requestMappingHandlerMapping;

    private FakeWorker worker;

    private String apiKey;
    private String session;
    private String filesKey;

    @BeforeEach
    void startASession() throws Exception {
        worker = new FakeWorker();
        workers.register("w1", worker.url(), FakeWorker.KEY, 1000, 1_000_000, NetworkLevel.OFF, Instant.now());
        apiKey = apiKeys.create("account-" + UUID.randomUUID(), "claude-code");
        session = startedSession();
        filesKey = sessions.findById(UUID.fromString(session)).orElseThrow().getFilesKey();
    }

    @AfterEach
    void stopTheWorker() {
        worker.close();
    }

    @Test
    void itOpensTheFilesOfItsSession() throws Exception {
        String files = SESSIONS + "/" + session + "/files";

        assertThat(send(filesKey, "PUT", files + "/data/sales.csv", "a,b").statusCode()).isEqualTo(201);
        assertThat(send(filesKey, "GET", files + "/data/sales.csv", "").body()).isEqualTo("a,b");
        assertThat(send(filesKey, "GET", files, "").body()).contains("data/sales.csv");
    }

    @Test
    void itOpensNothingElse() throws Exception {
        List<Endpoint> all = Endpoint.ofTheApi(requestMappingHandlerMapping);
        assertThat(all).containsAll(FILES).hasSizeGreaterThanOrEqualTo(15);
        int askedOfTheWorker = worker.received().size();

        for (Endpoint endpoint : all) {
            if (!FILES.contains(endpoint)) {
                assertRefused(endpoint.method(), endpoint.path(session));
            }
        }
        for (String path : List.of("/mcp", "/", "/nothing-here", SESSIONS + "/" + session + "/nothing-here")) {
            assertRefused("GET", path);
            assertRefused("POST", path);
        }

        assertThat(worker.received()).hasSize(askedOfTheWorker);
        assertThat(this.<String>read(apiKey, SESSIONS + "/" + session, "$.status")).isEqualTo("ACTIVE");
        assertThat(this.<Integer>read(apiKey, "/api/v1/jobs", "$.totalJobs")).isZero();
        assertThat(this.<Integer>read(apiKey, SESSIONS, "$.totalSessions")).isEqualTo(1);
    }

    /** With the same answer whether there is such a session or not. */
    @Test
    void itDoesNotOpenTheFilesOfAnotherSession() throws Exception {
        String another = startedSession();
        int askedOfTheWorker = worker.received().size();

        for (Endpoint endpoint : FILES) {
            for (String id : List.of(another, UUID.randomUUID().toString(), "nonsense")) {
                assertRefused(endpoint.method(), endpoint.path(id));
            }
        }

        assertThat(worker.received()).hasSize(askedOfTheWorker);
    }

    /** Each starts like a path that the key opens. */
    @ParameterizedTest
    @ValueSource(strings = {
        "/files/../exec", "/files/%2e%2e/exec", "/files/..;/exec", "/files/..%2Fexec", "/files;a=b/../exec",
        "/files/../../{another}/files/a.txt", "/files/%2e%2e/%2e%2e/{another}/files/a.txt",
        "/files/..;/..;/{another}/files/a.txt",
        "/files/..%2F..%2F{another}%2Ffiles%2Fa.txt", ";/../{another}/files/a.txt", "/../{another}/files/a.txt",
        "/%2e%2e/{another}/files/a.txt", "/files/..%5C..%5C{another}%5Cfiles%5Ca.txt", "%2F..%2F{another}/files/a.txt"
    })
    void itGetsNoFurtherWithAPathInDisguise(String path) throws Exception {
        String another = startedSession();
        worker.files.put("a.txt", "secret".getBytes(StandardCharsets.UTF_8));
        int askedOfTheWorker = worker.received().size();

        for (String method : List.of("GET", "PUT", "POST", "DELETE")) {
            HttpResponse<String> answer =
                    send(filesKey, method, SESSIONS + "/" + session + path.replace("{another}", another), "{}");

            // The rule lets some through, as a file outside /workspace, which no key can ask for.
            assertThat(answer.statusCode()).as(method).isBetween(400, 499);
        }

        assertThat(worker.received().stream().skip(askedOfTheWorker))
                .as("what the worker was asked for")
                .allSatisfy(asked -> assertThat(asked.path()).startsWith("/internal/sessions/" + session + "/files/"));
    }

    @Test
    void onceItsSessionHasEndedItOnlySaysSo() throws Exception {
        send(apiKey, "DELETE", SESSIONS + "/" + session, "");
        int askedOfTheWorker = worker.received().size();

        for (Endpoint endpoint : FILES) {
            HttpResponse<String> answer = send(filesKey, endpoint.method(), endpoint.path(session), "");
            assertThat(answer.statusCode()).as(endpoint.toString()).isEqualTo(409);
            assertThat(answer.body()).as(endpoint.toString()).contains("CLOSED");
        }

        assertThat(worker.received()).hasSize(askedOfTheWorker);
    }

    private void assertRefused(String method, String path) throws Exception {
        HttpResponse<String> answer = send(filesKey, method, path, "{}");

        assertThat(answer.statusCode()).as(method + " " + path).isEqualTo(403);
        assertThat(answer.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(JsonPath.<String>read(answer.body(), "$.detail"))
                .isEqualTo("This key opens only the files of the session it was made for.");
    }

    private String startedSession() throws Exception {
        HttpResponse<String> answer = send(apiKey, "POST", SESSIONS, "{\"environment\": \"python\"}");
        assertThat(answer.statusCode()).as(answer.body()).isEqualTo(201);
        return JsonPath.read(answer.body(), "$.id");
    }

    private <T> T read(String key, String path, String jsonPath) throws Exception {
        return JsonPath.read(send(key, "GET", path, "").body(), jsonPath);
    }

    private HttpResponse<String> send(String key, String method, String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .method(method, body.isEmpty() ? BodyPublishers.noBody() : BodyPublishers.ofString(body))
                .build();
        return http.send(request, BodyHandlers.ofString());
    }
}
