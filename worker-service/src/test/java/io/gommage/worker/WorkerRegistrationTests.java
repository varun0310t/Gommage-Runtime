package io.gommage.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.gommage.common.session.NetworkLevel;
import io.gommage.jobstore.Worker;
import io.gommage.jobstore.WorkerRepository;
import io.gommage.sandbox.SandboxProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** A real web server on a random port, so the row must name that port. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class WorkerRegistrationTests {

    private static final String WORKER_ID = "registration-test-worker";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("gommage.worker.id", () -> WORKER_ID);
        // Short, so the tests do not wait long for a heartbeat.
        registry.add("gommage.worker.heartbeat-every", () -> "1s");
        registry.add(
                "gommage.sandbox.jobs-dir",
                () -> Path.of("build", "test-registration-jobs").toAbsolutePath().toString());
    }

    @LocalServerPort
    private int port;

    @Autowired
    private WorkerRepository workers;

    @Test
    void theWorkerRegistersWhereItsHttpPortIs() {
        Worker worker = await().atMost(Duration.ofSeconds(5))
                .until(() -> workers.findById(WORKER_ID).orElse(null), row -> row != null);

        assertThat(worker.getBaseUrl()).isEqualTo("http://localhost:" + port);
        assertThat(worker.getMaxSessions()).isEqualTo(8);
        // As shipped: allowlists, but not the public internet.
        assertThat(worker.getMaxNetwork()).isEqualTo(NetworkLevel.ALLOWLIST);
    }

    @ParameterizedTest
    @CsvSource({
        "false, false, OFF",
        "false, true,  OFF",
        "true,  false, ALLOWLIST",
        "true,  true,  PUBLIC",
    })
    void theWorkerRegistersTheWidestNetworkItsEgressSettingsGive(
            boolean enabled, boolean allowPublic, NetworkLevel expected) {
        SandboxProperties.Egress egress = new SandboxProperties.Egress(
                enabled, allowPublic, "10.250.0.0/16", 28, "gommage-egress", "gommage-egress-proxy", 3128, 64, List.of(), 32);

        assertThat(WorkerRegistration.maxNetwork(egress)).isEqualTo(expected);
    }

    @Test
    void theHeartbeatKeepsTheRowFresh() {
        Instant before = await().atMost(Duration.ofSeconds(5))
                .until(() -> workers.findById(WORKER_ID).map(Worker::getLastSeenAt).orElse(null), seen -> seen != null);

        await().atMost(Duration.ofSeconds(5))
                .until(() -> workers.findById(WORKER_ID).map(Worker::getLastSeenAt).orElse(before), seen -> seen.isAfter(before));
    }

    @Test
    void aWorkerWhoseRowWasDeletedRegistersAgain() {
        await().atMost(Duration.ofSeconds(5)).until(() -> workers.existsById(WORKER_ID));

        workers.deleteById(WORKER_ID);

        await().atMost(Duration.ofSeconds(5)).until(() -> workers.existsById(WORKER_ID));
        assertThat(workers.findById(WORKER_ID).orElseThrow().getBaseUrl()).isEqualTo("http://localhost:" + port);
    }

    @Test
    void theRowSaysWhatItTakesToCallTheWorker() throws Exception {
        Worker worker = await().atMost(Duration.ofSeconds(5))
                .until(() -> workers.findById(WORKER_ID).orElse(null), row -> row != null);
        String key = worker.getAccessKey();
        String files = worker.getBaseUrl() + "/internal/sessions/" + UUID.randomUUID() + "/files";

        // Let through, and then there is no such session.
        assertThat(call(files, "Bearer " + key)).isEqualTo(404);
        for (String url : List.of(files, worker.getBaseUrl() + "/no-such-path", worker.getBaseUrl() + "/error")) {
            assertThat(call(url, null)).as(url).isEqualTo(401);
            assertThat(call(url, "Bearer ")).as(url).isEqualTo(401);
            assertThat(call(url, "Bearer " + "0".repeat(key.length()))).as(url).isEqualTo(401);
            assertThat(call(url, key)).as(url).isEqualTo(401);
        }
    }

    @Test
    void aWorkerMakesUpANewKeyAtEveryStart() {
        assertThat(new AccessKey().value()).matches("[0-9a-f]{64}").isNotEqualTo(new AccessKey().value());
    }

    private static int call(String url, String authorization) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url));
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        try (HttpClient http = HttpClient.newHttpClient()) {
            return http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }
}
