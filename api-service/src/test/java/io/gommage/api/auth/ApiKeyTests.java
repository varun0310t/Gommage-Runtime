package io.gommage.api.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import io.gommage.api.FakeWorker;
import io.gommage.api.TestKey;
import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.WorkspacePaths;
import io.gommage.jobstore.WorkerRepository;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublisher;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Over HTTP, so Tomcat and Spring Security see each URL exactly as a client sends it. */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        // The fake worker sends no heartbeats, so the check would end its sessions.
        properties = "gommage.workers.lost-check-every=1h")
@Import(TestcontainersConfiguration.class)
class ApiKeyTests {

    private static final String JOBS = "/api/v1/jobs";
    private static final String NO_KEY = null;

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private TestKey testKey;

    @Autowired
    private ApiKeys keys;

    @Autowired
    private WorkerRepository workers;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private RequestMappingHandlerMapping requestMappingHandlerMapping;

    private FakeWorker worker;

    @BeforeEach
    void startAWorker() {
        worker = new FakeWorker();
        workers.register("w1", worker.url(), 100, 100_000, NetworkLevel.OFF, Instant.now());
    }

    @AfterEach
    void stopTheWorker() {
        worker.close();
    }

    // ---- without a key that works -------------------------------------------------------------

    /** The endpoints come from Spring itself, so one that is added later is checked too. */
    @Test
    void everyEndpointRefusesARequestWithoutAKey() throws Exception {
        List<Endpoint> endpoints = requestMappingHandlerMapping.getHandlerMethods().keySet().stream()
                .flatMap(mapping -> Endpoint.of(mapping).stream())
                .toList();
        assertThat(endpoints).contains(new Endpoint("POST", JOBS)).hasSizeGreaterThanOrEqualTo(14);

        for (Endpoint endpoint : endpoints) {
            assertThat(send(endpoint.method(), endpoint.path(), NO_KEY).statusCode())
                    .as(endpoint.toString())
                    .isEqualTo(401);
        }
    }

    /**
     * /mcp is not among Spring's endpoints above. A library could answer on some of the others, and
     * the last ones are other ways to write the path of an endpoint.
     */
    @ParameterizedTest
    @ValueSource(strings = {
        "/mcp", "/", "/nothing-here", "/login", "/logout", "/actuator", "/.well-known/oauth-protected-resource",
        "/.well-known/oauth-protected-resource/mcp", "//api/v1/jobs", "/api//v1/jobs", "/api/v1/jobs;a=b", "/api;a=b/v1/jobs",
        "/%61pi/v1/jobs", "/mcp;a=b", "/error"
    })
    void everyOtherPathRefusesARequestWithoutAKeyToo(String path) throws Exception {
        assertThat(send("GET", path, NO_KEY).statusCode()).isEqualTo(401);
        assertThat(send("POST", path, NO_KEY).statusCode()).isEqualTo(401);
    }

    @Test
    void aMissingAWrongAndARevokedKeyGetTheSameAnswer() throws Exception {
        String revoked = keys.create(TestKey.ACCOUNT, "revoked");
        keys.revoke(TestKey.ACCOUNT, "revoked");
        String neverMade = "Bearer " + ApiKeyFormat.newKey();

        HttpResponse<String> missing = send("GET", JOBS, NO_KEY);

        assertThat(missing.statusCode()).isEqualTo(401);
        assertThat(missing.headers().firstValue("WWW-Authenticate")).hasValue("Bearer");
        assertThat(missing.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat((String) JsonPath.read(missing.body(), "$.detail"))
                .isEqualTo("This API needs a key that works, in the header 'Authorization: Bearer <key>'.");
        for (String other : List.of(neverMade, "Bearer " + revoked, "Bearer nonsense", "Bearer", "Bearer a key", "Basic dGVzdDp0ZXN0")) {
            HttpResponse<String> answer = send("GET", JOBS, other);
            assertThat(answer.statusCode()).as(other).isEqualTo(401);
            assertThat(answer.body()).as(other).isEqualTo(missing.body());
            assertThat(answer.headers().firstValue("WWW-Authenticate")).as(other).hasValue("Bearer");
        }
    }

    @Test
    void aKeyWorksUntilItIsRevoked() throws Exception {
        String bearer = "Bearer " + keys.create(TestKey.ACCOUNT, "short-lived");
        assertThat(send("GET", JOBS, bearer).statusCode()).isEqualTo(200);

        keys.revoke(TestKey.ACCOUNT, "short-lived");

        assertThat(send("GET", JOBS, bearer).statusCode()).isEqualTo(401);
        // The account's other keys go on working.
        assertThat(send("GET", JOBS, testKey.bearer()).statusCode()).isEqualTo(200);
    }

    /** URLs end up in logs and in browser histories. */
    @Test
    void aKeyInTheUrlIsNotTaken() throws Exception {
        String key = testKey.bearer().substring("Bearer ".length());

        assertThat(send("GET", JOBS + "?access_token=" + key, NO_KEY).statusCode()).isEqualTo(401);
    }

    /** A 401 would tell the owner of a good key that it is wrong. */
    @Test
    void aKeyThatCannotBeLookedUpIs503() throws Exception {
        jdbc.execute("alter table api_keys rename to api_keys_out_of_reach");
        try {
            HttpResponse<String> answer = send("GET", JOBS, testKey.bearer());

            assertThat(answer.statusCode()).isEqualTo(503);
            assertThat(answer.headers().firstValue("Content-Type")).hasValue("application/problem+json");
            assertThat((String) JsonPath.read(answer.body(), "$.detail"))
                    .isEqualTo("Your key could not be checked. Try again shortly.");
        } finally {
            jdbc.execute("alter table api_keys_out_of_reach rename to api_keys");
        }
    }

    // ---- with a key ---------------------------------------------------------------------------

    /** Left to itself, Spring Security would turn away the URLs of many of these. */
    @ParameterizedTest(name = "[{index}]")
    @ValueSource(strings = {
        "100%.txt", "50%25.txt", "%2F.txt", "%2e%2e", "a;b.txt", "it's (1).txt", "a+b&c=d?e#f.txt", "a:b*c|d<e>.txt",
        "\"quoted\".txt", "%5C%00.txt", "ünï/ço dé.txt", "日本語.txt", ".hidden", "a..b.txt", "trailing.", "new\nline.txt",
        "carriage\rreturn.txt", "tab\t.txt", "control\u0001.txt", "line\u2028separator.txt", "paragraph\u2029separator.txt"
    })
    void aFileOfAnyNameGoesUpAndComesBack(String name) throws Exception {
        String file = "/api/v1/sessions/" + startedSession() + "/files/" + WorkspacePaths.inUrl(name);

        HttpResponse<String> upload = send("PUT", file, testKey.bearer(), "text/plain", BodyPublishers.ofString("hello"));
        HttpResponse<String> download = send("GET", file, testKey.bearer());

        assertThat(upload.statusCode()).isEqualTo(201);
        assertThat(worker.files).containsOnlyKeys(name);
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).isEqualTo("hello");
    }

    @Test
    void aDoubleSlashInAFilesPathCountsAsOne() throws Exception {
        String files = "/api/v1/sessions/" + startedSession() + "/files/";
        worker.files.put("data/sales.csv", new byte[] {'1'});

        assertThat(send("GET", files + "data//sales.csv", testKey.bearer()).body()).isEqualTo("1");
    }

    /** As curl --data-binary sends it. Looking for a key among a form's fields would use up the file. */
    @Test
    void anUploadThatLooksLikeAFormArrivesAsItWasSent() throws Exception {
        String file = "/api/v1/sessions/" + startedSession() + "/files/data.txt";

        send("PUT", file, testKey.bearer(), "application/x-www-form-urlencoded", BodyPublishers.ofString("a=1&b=%20"));

        assertThat(worker.files.get("data.txt")).asString().isEqualTo("a=1&b=%20");
    }

    // ---- helpers ------------------------------------------------------------------------------

    private String startedSession() throws Exception {
        HttpResponse<String> created = send("POST", "/api/v1/sessions", testKey.bearer(), "application/json",
                BodyPublishers.ofString("{\"environment\": \"python\"}"));
        assertThat(created.statusCode()).isEqualTo(201);
        return JsonPath.read(created.body(), "$.id");
    }

    /** @param authorization {@link #NO_KEY} for none */
    private HttpResponse<String> send(String method, String path, String authorization) throws Exception {
        return send(method, path, authorization, null, BodyPublishers.noBody());
    }

    private HttpResponse<String> send(
            String method, String path, String authorization, String contentType, BodyPublisher body)
            throws IOException, InterruptedException {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).method(method, body);
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        if (contentType != null) {
            request.header("Content-Type", contentType);
        }
        return http.send(request.build(), BodyHandlers.ofString());
    }

    private record Endpoint(String method, String path) {

        /** With made-up values for the variables in its path. */
        static List<Endpoint> of(RequestMappingInfo mapping) {
            List<String> methods = mapping.getMethodsCondition().getMethods().stream().map(Enum::name).toList();
            return mapping.getPathPatternsCondition().getPatternValues().stream()
                    .map(pattern -> pattern.replace("{id}", UUID.randomUUID().toString()).replace("{*path}", "a.txt"))
                    .flatMap(path -> (methods.isEmpty() ? List.of("GET") : methods)
                            .stream().map(method -> new Endpoint(method, path)))
                    .toList();
        }
    }
}
