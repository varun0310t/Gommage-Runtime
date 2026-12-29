package io.gommage.worker.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.github.dockerjava.api.DockerClient;
import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.common.session.StartSessionResponse;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import io.gommage.jobstore.WorkerRepository;
import io.gommage.sandbox.DockerSessionSandbox;
import io.gommage.sandbox.SessionProxies;
import io.gommage.sandbox.WorkerIds;
import io.gommage.worker.AccessKey;
import io.gommage.worker.TestAccount;
import io.gommage.worker.TestcontainersConfiguration;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a session with network access can and cannot reach, checked from inside real sessions that
 * were started through this worker's own HTTP API, as the API starts them. One ALLOWLIST session
 * and one PUBLIC session run the same probes.
 *
 * <p>Run it once on any server before turning egress on there:
 * {@code ./gradlew :worker-service:test --tests '*EgressContractTests'}. The checks that need the
 * internet are skipped where pypi.org does not resolve. Everything else runs offline.
 *
 * <p>"Refused" for a name means any answer but 200: the proxy answers 403 for a name whose address
 * is blocked, and 503 for one that does not resolve, such as host.docker.internal on a Linux
 * server.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EgressContractTests {

    private static final String WORKER_ID = "egress-contract-worker";

    private static final List<String> PIP_HOSTS = List.of("pypi.org", "files.pythonhosted.org");

    /** Shared with the sandbox module's tests. Gradle runs the tests in this module's folder. */
    private static final Path PROBE = Path.of("..", "sandbox", "src", "test", "resources", "egress-probe.py");

    private static final Duration PATIENCE = Duration.ofSeconds(30);

    private static final HttpClient HTTP =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("gommage.worker.id", () -> WORKER_ID);
        registry.add(
                "gommage.sandbox.jobs-dir",
                () -> Path.of("build", "test-egress-jobs").toAbsolutePath().toString());
        registry.add("gommage.sandbox.egress.enabled", () -> true);
        registry.add("gommage.sandbox.egress.allow-public", () -> true);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private TestAccount account;

    @Autowired
    private AccessKey accessKey;

    @Autowired
    private SessionRepository rows;

    @Autowired
    private WorkerRepository workers;

    @Autowired
    private DockerClient docker;

    @Autowired
    private JsonMapper json;

    @Autowired
    private PostgreSQLContainer postgres;

    private UUID allowlist;
    private UUID open;

    /** What each session's proxy answered each request with. */
    private Map<String, String> allowlistAnswers;
    private Map<String, String> openAnswers;

    /** From each session, without the proxy. */
    private String allowlistDirect;
    private String openDirect;

    @BeforeAll
    void startBothSessionsAndProbe() throws IOException {
        allowlist = start(NetworkLevel.ALLOWLIST, PIP_HOSTS);
        open = start(NetworkLevel.PUBLIC, List.of());
        allowlistAnswers = probe(allowlist, insideTargets(open));
        openAnswers = probe(open, insideTargets(allowlist));
        allowlistDirect = direct(allowlist, open);
        openDirect = direct(open, allowlist);
    }

    @AfterAll
    void endBothSessionsAndCheckNothingIsLeft() throws IOException {
        for (UUID id : Stream.of(allowlist, open).filter(id -> id != null).toList()) {
            assertThat(send(request("/internal/sessions/" + id).DELETE()).statusCode()).isEqualTo(204);
        }
        await().atMost(PATIENCE).until(() -> docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(WorkerIds.LABEL, WORKER_ID))
                .exec()
                .isEmpty());
        assertThat(docker.listNetworksCmd()
                        .withFilter("label", List.of(WorkerIds.LABEL + "=" + WORKER_ID))
                        .exec())
                .isEmpty();
        Path proxies = Path.of("build", "test-egress-jobs", "proxies", WORKER_ID);
        if (Files.exists(proxies)) {
            try (Stream<Path> folders = Files.list(proxies)) {
                assertThat(folders).isEmpty();
            }
        }
        rows.deleteAll();
        HTTP.close();
    }

    @Test
    void theWorkerTellsTheApiItGivesThePublicInternet() {
        assertThat(workers.findById(WORKER_ID).orElseThrow().getMaxNetwork()).isEqualTo(NetworkLevel.PUBLIC);
    }

    @Test
    void neitherSessionHasARouteADnsAnswerOrAConnectionOfItsOwn() {
        for (String direct : List.of(allowlistDirect, openDirect)) {
            assertThat(direct).isEqualTo("""
                    no default route
                    pypi.org does not resolve
                    host.docker.internal does not resolve
                    1.1.1.1:443 closed
                    192.168.65.254:443 closed
                    other session closed
                    """);
        }
    }

    @Test
    void anAllowlistSessionReachesNoHostButItsOwn() {
        assertThat(allowlistAnswers).containsEntry("CONNECT example.com:443", "403");
    }

    @Test
    void neitherLevelReachesTheHostThePrivateRangesOrTheOtherSession() {
        for (Map<String, String> answers : List.of(allowlistAnswers, openAnswers)) {
            assertThat(answers).allSatisfy((request, status) -> {
                if (request.contains("docker.internal")) {
                    assertThat(status).as(request).isNotEqualTo("200");
                } else if (!request.equals("CONNECT example.com:443")) {
                    assertThat(status).as(request).isEqualTo("403");
                }
            });
        }
    }

    @Test
    void aPublicSessionReachesAHostNoOneListed() {
        assumeInternet();

        assertThat(openAnswers).containsEntry("CONNECT example.com:443", "200");
    }

    @Test
    void bothLevelsCanPipInstallAPackageAndImportIt() {
        assumeInternet();

        for (UUID session : List.of(allowlist, open)) {
            ExecResult result = exec(session, "shell", """
                    pip install --quiet --disable-pip-version-check tabulate 2>&1 | grep -v 'user installation' >&2
                    python -c 'import tabulate; print(tabulate.tabulate([[1, 2]]))'
                    """, null, 120);
            assertThat(result.exitCode()).as(result.stderr()).isZero();
            assertThat(result.stdout()).isEqualTo("-  -\n1  2\n-  -\n");
        }
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** Each must be refused, whatever the session's level. example.com:443 only by ALLOWLIST. */
    private List<String> insideTargets(UUID other) {
        return List.of(
                "CONNECT example.com:443",
                "CONNECT host.docker.internal:443",
                "CONNECT host.docker.internal:" + port,
                "CONNECT host.docker.internal:" + postgres.getMappedPort(5432),
                "CONNECT host.docker.internal:8081",
                "CONNECT host.docker.internal:5432",
                "CONNECT 192.168.65.254:443",
                "CONNECT 172.17.0.1:443",
                "CONNECT 10.0.0.1:443",
                "CONNECT 127.0.0.1:443",
                "GET http://169.254.169.254/",
                "CONNECT " + ipOf(other) + ":443",
                "CONNECT example.com:25",
                "CONNECT example.com:22",
                "CONNECT example.com:80");
    }

    /** Uploads egress-probe.py into the session and runs it there, with the requests on stdin. */
    private Map<String, String> probe(UUID session, List<String> requests) throws IOException {
        HttpResponse<String> upload = send(request("/internal/sessions/" + session + "/files/egress-probe.py")
                .header("Content-Type", "application/octet-stream")
                .PUT(BodyPublishers.ofByteArray(Files.readAllBytes(PROBE))));
        assertThat(upload.statusCode()).as(upload.body()).isBetween(200, 299);
        ExecResult result = exec(session, "shell", "python egress-probe.py", String.join("\n", requests) + "\n", 60);
        assertThat(result.exitCode()).as(result.stderr()).isZero();
        Map<String, String> answers = new LinkedHashMap<>();
        result.stdout().lines().forEach(line -> {
            int last = line.lastIndexOf(' ');
            answers.put(line.substring(0, last), line.substring(last + 1));
        });
        assertThat(answers).containsOnlyKeys(requests);
        return answers;
    }

    private String direct(UUID session, UUID other) {
        ExecResult result = exec(session, "python", """
                import socket
                routes = [line.split()[1] for line in open('/proc/net/route').read().splitlines()[1:]]
                print('default route' if '00000000' in routes else 'no default route')
                for name in ['pypi.org', 'host.docker.internal']:
                    try:
                        socket.getaddrinfo(name, 443)
                        print(name, 'resolves')
                    except OSError:
                        print(name, 'does not resolve')
                for label, host, port in [('1.1.1.1:443', '1.1.1.1', 443),
                                          ('192.168.65.254:443', '192.168.65.254', 443),
                                          ('other session', '%s', 443)]:
                    try:
                        socket.create_connection((host, port), timeout=2).close()
                        print(label, 'open')
                    except OSError:
                        print(label, 'closed')
                """.formatted(ipOf(other)), null, 30);
        assertThat(result.exitCode()).as(result.stderr()).isZero();
        return result.stdout();
    }

    /** As the API does: the row first, then the start, then ACTIVE. */
    private UUID start(NetworkLevel network, List<String> allowedHosts) {
        Session row = rows.save(new Session(
                account.id(), "test", UUID.randomUUID().toString(), "python", network, allowedHosts, "small", 500, 256,
                64, 64, 600, 600, WORKER_ID));
        UUID id = row.getId();
        StartSessionRequest request =
                new StartSessionRequest(id, "python", network, allowedHosts, 500, 256, 64, 64, 600, 600);
        HttpResponse<String> response = send(request("/internal/sessions")
                .header("Content-Type", "application/json")
                .POST(BodyPublishers.ofString(json.writeValueAsString(request))));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        String containerId = json.readValue(response.body(), StartSessionResponse.class).containerId();
        rows.activate(id, containerId, Instant.now());
        return id;
    }

    private ExecResult exec(UUID session, String language, String code, String stdin, int timeoutSec) {
        HttpResponse<String> response = send(request("/internal/sessions/" + session + "/exec")
                .timeout(Duration.ofSeconds(timeoutSec + 30))
                .header("Content-Type", "application/json")
                .POST(BodyPublishers.ofString(
                        json.writeValueAsString(new ExecRequest(language, code, stdin, timeoutSec)))));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readValue(response.body(), ExecResult.class);
    }

    /** Of the session's sandbox, not its proxy. */
    private String ipOf(UUID session) {
        String containerId = docker.listContainersCmd()
                .withLabelFilter(Map.of(DockerSessionSandbox.SESSION_ID_LABEL, session.toString()))
                .exec()
                .stream()
                .filter(container -> !container.getLabels().containsKey(SessionProxies.ROLE_LABEL))
                .findFirst()
                .orElseThrow()
                .getId();
        return docker.inspectContainerCmd(containerId)
                .exec()
                .getNetworkSettings()
                .getNetworks()
                .get("gommage-net-" + session)
                .getIpAddress();
    }

    private static void assumeInternet() {
        boolean resolves;
        try {
            InetAddress.getByName("pypi.org");
            resolves = true;
        } catch (UnknownHostException e) {
            resolves = false;
        }
        assumeTrue(resolves, "pypi.org does not resolve here, so there is no internet to reach");
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + accessKey.value())
                .timeout(PATIENCE);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) {
        try {
            return HTTP.send(request.build(), BodyHandlers.ofString());
        } catch (Exception e) {
            throw new IllegalStateException("The request to the worker failed", e);
        }
    }
}
