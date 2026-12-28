package io.gommage.worker.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.Container;
import com.jayway.jsonpath.JsonPath;
import io.gommage.common.job.FailureReason;
import io.gommage.common.job.JobStatus;
import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.common.session.StartSessionResponse;
import io.gommage.jobstore.Session;
import io.gommage.jobstore.SessionRepository;
import io.gommage.sandbox.SessionSandbox;
import io.gommage.sandbox.SessionSpec;
import io.gommage.sandbox.WorkerIds;
import io.gommage.worker.AccessKey;
import io.gommage.worker.TestAccount;
import io.gommage.worker.TestcontainersConfiguration;
import io.gommage.worker.WorkerRecovery;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Each test plays the API: it inserts the row as STARTING, asks the worker to start the session,
 * and marks the row ACTIVE. Needs Docker and the sandbox-python image, which the Gradle test task
 * builds first.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
class WorkerSessionTests {

    private static final String WORKER_ID = "session-test-worker";
    private static final String ANOTHER_WORKER = "another-worker";
    private static final int MAX_SESSIONS = 2;
    /** Room for two sessions as place() makes them, with 256 MB of memory and 16 MB of /workspace. */
    private static final int SESSION_MEMORY_MB = 600;
    /** Small, so an upload that does not fit is quick to send. */
    private static final int WORKSPACE_MB = 16;
    private static final int PROCESSES = 64;
    private static final Duration PATIENCE = Duration.ofSeconds(30);

    private static final HttpClient HTTP =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @DynamicPropertySource
    static void settings(DynamicPropertyRegistry registry) {
        registry.add("gommage.worker.id", () -> WORKER_ID);
        registry.add("gommage.worker.max-sessions", () -> MAX_SESSIONS);
        registry.add("gommage.worker.session-memory-mb", () -> SESSION_MEMORY_MB);
        // Short, so idle and crashed sessions are ended quickly.
        registry.add("gommage.worker.session-check-every", () -> "1s");
        // Inside the project folder: Docker Desktop only mounts folders under the home directory.
        registry.add(
                "gommage.sandbox.jobs-dir",
                () -> Path.of("build", "test-session-jobs").toAbsolutePath().toString());
        // An environment whose image does not exist, to see what a container that cannot start does.
        registry.add("gommage.sandbox.sessions.environments.broken.image", () -> "gommage-no-such-image");
        // So a networked session's 503 can be seen. EgressContractTests starts networked sessions.
        registry.add("gommage.sandbox.egress.enabled", () -> false);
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
    private Sessions sessions;

    @Autowired
    private SessionSandbox sessionSandbox;

    @Autowired
    private WorkerRecovery recovery;

    @Autowired
    private DockerClient docker;

    @Autowired
    private JsonMapper json;

    private final List<UUID> placed = new ArrayList<>();

    @AfterEach
    void deleteEverythingAndCheckNothingIsLeft() {
        for (UUID id : placed) {
            assertThat(delete(id).statusCode()).isEqualTo(204);
        }
        await().atMost(PATIENCE).until(() -> placed.stream().noneMatch(sessions::holds));
        await().atMost(PATIENCE).until(() -> containersOfThisWorker().isEmpty());
        rows.deleteAll();
    }

    @AfterAll
    static void closeClient() {
        HTTP.close();
    }

    // ---- starting and running ---------------------------------------------------------------

    @Test
    void filesCarryOverFromOneExecToTheNextAndDeleteRemovesTheContainer() {
        UUID id = placeAndStart();
        Instant activatedAt = rows.findById(id).orElseThrow().getLastUsedAt();
        assertThat(containersOfThisWorker()).hasSize(1);

        assertThat(execOk(id, "python", "open('notes.txt', 'w').write('hello')").status())
                .isEqualTo(JobStatus.SUCCEEDED);
        ExecResult read = execOk(id, "shell", "cat notes.txt");
        assertThat(read.stdout()).isEqualTo("hello");
        assertThat(read.stderr()).isEmpty();
        // Each exec moves the last use forward.
        assertThat(rows.findById(id).orElseThrow().getLastUsedAt()).isAfter(activatedAt);

        assertThat(delete(id).statusCode()).isEqualTo(204);

        assertThat(sessions.holds(id)).isFalse();
        assertThat(containersOfThisWorker()).isEmpty();
        // The API ends the row as CLOSED. The worker leaves it alone.
        assertThat(rows.findById(id).orElseThrow().getStatus()).isEqualTo(SessionStatus.ACTIVE);
        // Deleting again, or deleting a session this worker never had, is not an error.
        assertThat(delete(id).statusCode()).isEqualTo(204);
        assertThat(delete(UUID.randomUUID()).statusCode()).isEqualTo(204);
    }

    @Test
    void anExecResultUsesTheJobValues() {
        UUID id = placeAndStart();

        ExecResult failed = execOk(id, "python", "import sys\nprint('oops', file=sys.stderr)\nsys.exit(3)");
        assertThat(failed.status()).isEqualTo(JobStatus.FAILED);
        assertThat(failed.failureReason()).isEqualTo(FailureReason.NON_ZERO_EXIT);
        assertThat(failed.exitCode()).isEqualTo(3);
        assertThat(failed.stderr()).isEqualTo("oops\n");

        ExecResult slow = resultOf(exec(id, new ExecRequest("shell", "sleep 30", null, 1)));
        assertThat(slow.status()).isEqualTo(JobStatus.TIMED_OUT);
        assertThat(slow.failureReason()).isNull();

        ExecResult ok = execOk(id, "shell", "echo still here");
        assertThat(ok.status()).isEqualTo(JobStatus.SUCCEEDED);
        assertThat(ok.failureReason()).isNull();
        assertThat(ok.exitCode()).isZero();
        assertThat(ok.stdout()).isEqualTo("still here\n");
    }

    @Test
    void twoSlowExecsRunOneAfterTheOtherInTheOrderTheyCame() throws Exception {
        UUID id = placeAndStart();

        CompletableFuture<HttpResponse<String>> first =
                execAsync(id, "echo start-a >> log; sleep 1; echo end-a >> log");
        // So the first is surely in line before the second is sent.
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(20)).until(() -> sessions.execsInLine(id) == 1);
        CompletableFuture<HttpResponse<String>> second =
                execAsync(id, "echo start-b >> log; sleep 1; echo end-b >> log");

        assertThat(first.get(30, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(second.get(30, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        // Side by side, the lines would mix.
        assertThat(execOk(id, "shell", "cat log").stdout().lines())
                .containsExactly("start-a", "end-a", "start-b", "end-b");
    }

    @Test
    void withOneExecRunningAndFourWaitingTheNextGets429() throws Exception {
        UUID id = placeAndStart();

        List<CompletableFuture<HttpResponse<String>>> inLine = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            inLine.add(execAsync(id, "sleep 2"));
        }
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(20)).until(() -> sessions.execsInLine(id) == 5);

        HttpResponse<String> tooMany = exec(id, new ExecRequest("shell", "echo too many", null, 10));
        assertThat(tooMany.statusCode()).isEqualTo(429);

        for (CompletableFuture<HttpResponse<String>> exec : inLine) {
            assertThat(exec.get(60, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }
        // Once the line is short again, execs are taken again.
        assertThat(execOk(id, "shell", "echo hi").stdout()).isEqualTo("hi\n");
    }

    // ---- ending -----------------------------------------------------------------------------

    @Test
    void aSessionWithNoExecForItsIdleTimeoutEndsAsIdleTimeout() {
        UUID id = place("python", WORKER_ID, 2, 600);
        startAndActivate(id);

        assertThat(awaitEnded(id).getEndReason()).isEqualTo(SessionEndReason.IDLE_TIMEOUT);
        await().atMost(PATIENCE).until(() -> containersOfThisWorker().isEmpty());
        assertThat(sessions.holds(id)).isFalse();
    }

    @Test
    void aContainerRemovedBehindTheWorkersBackEndsAsCrashed() {
        UUID id = place("python", WORKER_ID, 300, 600);
        String containerId = startAndActivate(id);

        docker.removeContainerCmd(containerId).withForce(true).exec();

        assertThat(awaitEnded(id).getEndReason()).isEqualTo(SessionEndReason.CRASHED);
        HttpResponse<String> next = exec(id, new ExecRequest("shell", "echo hi", null, 10));
        assertThat(next.statusCode()).isEqualTo(409);
        assertThat((String) JsonPath.read(next.body(), "$.endReason")).isEqualTo("CRASHED");
    }

    @Test
    void anExecRunningWhenItsSessionIsDeletedGets409Closed() throws Exception {
        UUID id = place("python", WORKER_ID, 300, 600);
        String containerId = startAndActivate(id);
        CompletableFuture<HttpResponse<String>> running = HTTP.sendAsync(
                execRequest(id, new ExecRequest("shell", "sleep 30", null, 60)).build(), BodyHandlers.ofString());
        // Not only in line: its process runs in the container.
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(50)).until(() -> runs(containerId, "sleep 30"));

        assertThat(delete(id).statusCode()).isEqualTo(204);

        // Removing the container kills the exec, which on its own looks like any other kill.
        HttpResponse<String> response = running.get(30, TimeUnit.SECONDS);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(409);
        assertThat((String) JsonPath.read(response.body(), "$.endReason")).isEqualTo("CLOSED");
    }

    @Test
    void aSessionEndedBySomeoneElseHasItsContainerRemovedAndItsRowLeftAsItWas() {
        UUID id = placeAndStart();
        rows.end(id, SessionEndReason.WORKER_LOST, Instant.now());
        Session ended = rows.findById(id).orElseThrow();

        await().atMost(PATIENCE).until(() -> !sessions.holds(id));
        await().atMost(PATIENCE).until(() -> containersOfThisWorker().isEmpty());

        Session afterwards = rows.findById(id).orElseThrow();
        assertThat(afterwards.getEndReason()).isEqualTo(SessionEndReason.WORKER_LOST);
        assertThat(afterwards.getEndedAt()).isEqualTo(ended.getEndedAt());
    }

    // ---- refusals ---------------------------------------------------------------------------

    @Test
    void aFullWorkerRefusesAnotherSession() {
        for (int i = 0; i < MAX_SESSIONS; i++) {
            placeAndStart();
        }
        UUID tooMany = place("python", WORKER_ID, 300, 600);

        assertThat(start(tooMany).statusCode()).isEqualTo(503);

        assertThat(containersOfThisWorker()).hasSize(MAX_SESSIONS);
        // Ending it as START_FAILED is the API's job.
        assertThat(rows.findById(tooMany).orElseThrow().getStatus()).isEqualTo(SessionStatus.STARTING);
    }

    @Test
    void aWorkerRefusesASessionItHasNoMemoryLeftFor() {
        placeAndStart();
        UUID tooBig = place("python", WORKER_ID, 300, 600);

        // 256 + 100 MB, where 600 - 272 MB are left: a place is left, but not the memory.
        HttpResponse<String> response = start(tooBig, 100, PROCESSES);

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("has 328 MB of its 600 MB for sessions left, and this session needs 356 MB");
        assertThat(containersOfThisWorker()).hasSize(1);
    }

    @Test
    void aSessionWithNoWorkspaceOrNoProcessesIsRefused() {
        assertThat(start(place("python", WORKER_ID, 300, 600), 0, PROCESSES).statusCode()).isEqualTo(400);
        assertThat(start(place("python", WORKER_ID, 300, 600), WORKSPACE_MB, 0).statusCode()).isEqualTo(400);

        assertThat(containersOfThisWorker()).isEmpty();
    }

    @Test
    void aNetworkedSessionGets503WhileEgressIsOff() {
        HttpResponse<String> response =
                start(place("python", WORKER_ID, 300, 600), NetworkLevel.ALLOWLIST, List.of("pypi.org"));

        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(JsonPath.<String>read(response.body(), "$.detail"))
                .isEqualTo("Worker " + WORKER_ID + " cannot give sessions ALLOWLIST network access");
        assertThat(start(place("python", WORKER_ID, 300, 600), NetworkLevel.PUBLIC, List.of()).statusCode())
                .isEqualTo(503);
        assertThat(containersOfThisWorker()).isEmpty();
    }

    @Test
    void allowedHostsThatBreakTheRulesAreRefusedWithTheRule() {
        HttpResponse<String> withUrl =
                start(place("python", WORKER_ID, 300, 600), NetworkLevel.ALLOWLIST, List.of("https://pypi.org"));
        HttpResponse<String> withNone =
                start(place("python", WORKER_ID, 300, 600), NetworkLevel.ALLOWLIST, List.of());
        HttpResponse<String> offWithHosts =
                start(place("python", WORKER_ID, 300, 600), NetworkLevel.OFF, List.of("pypi.org"));

        assertThat(withUrl.statusCode()).isEqualTo(400);
        assertThat(JsonPath.<String>read(withUrl.body(), "$.detail"))
                .isEqualTo("'https://pypi.org' must be a bare hostname such as pypi.org, without a scheme, port or path");
        assertThat(withNone.statusCode()).isEqualTo(400);
        assertThat(JsonPath.<String>read(withNone.body(), "$.detail"))
                .isEqualTo("an ALLOWLIST network needs at least one allowed host");
        assertThat(offWithHosts.statusCode()).isEqualTo(400);
        assertThat(containersOfThisWorker()).isEmpty();
    }

    @Test
    void unknownEnvironmentsLanguagesAndSessionsAreRefused() {
        UUID ruby = place("ruby", WORKER_ID, 300, 600);
        assertThat(start(ruby).statusCode()).isEqualTo(400);

        UUID id = placeAndStart();
        assertThat(exec(id, new ExecRequest("ruby", "puts 1", null, 10)).statusCode()).isEqualTo(400);
        assertThat(exec(id, new ExecRequest("python", "print(1)", null, 0)).statusCode()).isEqualTo(400);
        assertThat(exec(UUID.randomUUID(), new ExecRequest("python", "print(1)", null, 10)).statusCode())
                .isEqualTo(404);
        assertThat(start(id).statusCode()).isEqualTo(409);

        // None of that hurt the session.
        assertThat(execOk(id, "python", "print(1)").stdout()).isEqualTo("1\n");
    }

    @Test
    void aContainerThatCannotStartGives500WithoutDockerDetails() {
        UUID id = place("broken", WORKER_ID, 300, 600);

        HttpResponse<String> response = start(id);

        assertThat(response.statusCode()).isEqualTo(500);
        assertThat(response.body()).doesNotContain("gommage-no-such-image");
        assertThat(sessions.holds(id)).isFalse();
        // The place it took while starting is free again.
        for (int i = 0; i < MAX_SESSIONS; i++) {
            placeAndStart();
        }
    }

    // ---- recovery after a crash ---------------------------------------------------------------

    @Test
    void recoveryRemovesALeftoverContainerAndEndsItsRowAsWorkerLost() throws Exception {
        // A container and an ACTIVE row with nothing in this process holding them: what a killed
        // worker leaves behind.
        UUID mine = place("python", WORKER_ID, 300, 600);
        String containerId = sessionSandbox.start(new SessionSpec(
                mine, WORKER_ID, "python", NetworkLevel.OFF, List.of(), 500, 256, WORKSPACE_MB, PROCESSES, 600));
        rows.activate(mine, containerId, Instant.now());
        UUID elsewhere = place("python", ANOTHER_WORKER, 300, 600);

        assertThat(recovery.endLostSessions()).isEqualTo(1);

        Session lost = rows.findById(mine).orElseThrow();
        assertThat(lost.getStatus()).isEqualTo(SessionStatus.ENDED);
        assertThat(lost.getEndReason()).isEqualTo(SessionEndReason.WORKER_LOST);
        assertThat(containersOfThisWorker()).isEmpty();
        assertThat(rows.findById(elsewhere).orElseThrow().getStatus()).isEqualTo(SessionStatus.STARTING);
    }

    // ---- files ------------------------------------------------------------------------------

    @Test
    void filesGoInAndComeOutByteForByte() {
        UUID id = placeAndStart();
        Instant activatedAt = rows.findById(id).orElseThrow().getLastUsedAt();
        byte[] content = new byte[3 * 1024 * 1024];
        new Random(7).nextBytes(content);

        HttpResponse<String> uploaded = upload(id, "data/my%20blob.bin", content);

        assertThat(uploaded.statusCode()).as(uploaded.body()).isEqualTo(201);
        assertThat((String) JsonPath.read(uploaded.body(), "$.path")).isEqualTo("data/my blob.bin");
        assertThat(((Number) JsonPath.read(uploaded.body(), "$.size")).longValue()).isEqualTo(content.length);
        assertThat(rows.findById(id).orElseThrow().getLastUsedAt()).isAfter(activatedAt);
        assertThat(paths(id)).containsExactly("data", "data/my blob.bin");
        assertThat(execOk(id, "shell", "wc -c < 'data/my blob.bin'").stdout().strip())
                .isEqualTo(Integer.toString(content.length));

        HttpResponse<byte[]> downloaded = download(id, "data/my%20blob.bin");

        assertThat(downloaded.statusCode()).isEqualTo(200);
        assertThat(downloaded.headers().firstValueAsLong("Content-Length")).hasValue(content.length);
        assertThat(downloaded.body()).isEqualTo(content);
    }

    @Test
    void aMissingFileGets404NamingItsPathAndTheSessionGoesOn() {
        UUID id = placeAndStart();
        execOk(id, "shell", "mkdir folder");

        HttpResponse<byte[]> missing = download(id, "missing.txt");
        assertThat(missing.statusCode()).isEqualTo(404);
        assertThat((String) JsonPath.read(text(missing), "$.path")).isEqualTo("missing.txt");
        assertThat(download(id, "folder").statusCode()).isEqualTo(404);

        // A session this worker does not hold has no path in its 404.
        HttpResponse<byte[]> notHeld = download(UUID.randomUUID(), "missing.txt");
        assertThat(notHeld.statusCode()).isEqualTo(404);
        assertThat(text(notHeld)).doesNotContain("\"path\"");

        assertThat(sessions.holds(id)).isTrue();
        assertThat(execOk(id, "shell", "echo still here").stdout()).isEqualTo("still here\n");
    }

    @Test
    void uploadsThatCannotBeWrittenAreRefusedAndLeaveNothingBehind() {
        UUID id = placeAndStart();
        execOk(id, "shell", "mkdir data");

        assertThat(upload(id, "data", "x".getBytes(StandardCharsets.UTF_8)).statusCode()).isEqualTo(400);
        // Without a length up front, so the worker only finds out by reading.
        assertThat(uploadStreamed(id, "big.bin", new byte[16 * 1024 * 1024 + 1]).statusCode()).isEqualTo(413);
        assertThat(upload(id, "a.bin", new byte[10 * 1024 * 1024]).statusCode()).isEqualTo(201);
        // Fits on its own, but not next to a.bin.
        assertThat(upload(id, "b.bin", new byte[10 * 1024 * 1024]).statusCode()).isEqualTo(413);

        assertThat(paths(id)).containsExactly("a.bin", "data");
    }

    @Test
    void eachSessionTakesUploadsUpToItsOwnWorkspaceSize() {
        UUID small = place("python", WORKER_ID, 300, 600);
        assertThat(start(small, 8, PROCESSES).statusCode()).isEqualTo(201);
        UUID large = place("python", WORKER_ID, 300, 600);
        assertThat(start(large, 24, PROCESSES).statusCode()).isEqualTo(201);

        assertThat(upload(small, "a.bin", new byte[10 * 1024 * 1024]).statusCode()).isEqualTo(413);
        assertThat(upload(large, "a.bin", new byte[20 * 1024 * 1024]).statusCode()).isEqualTo(201);
    }

    /** As when the API stops an upload that has passed its size limit. */
    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void anUploadCutOffMidwayLeavesNothingBehindAndIsNoError(CapturedOutput output) throws IOException {
        UUID id = placeAndStart();
        String failed = "Could not work on the files of session " + id;
        LoggingSystem logging = LoggingSystem.get(getClass().getClassLoader());
        logging.setLogLevel(SessionExceptionHandler.class.getName(), LogLevel.DEBUG);
        try {
            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
                OutputStream out = socket.getOutputStream();
                out.write(("PUT /internal/sessions/" + id + "/files/cut.bin HTTP/1.1\r\nHost: localhost\r\n"
                        + "Authorization: Bearer " + accessKey.value() + "\r\n"
                        + "Content-Type: application/octet-stream\r\nContent-Length: 1000000\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
                out.write(new byte[1000]);
                out.flush();
            }
            await().atMost(PATIENCE).until(() -> output.getOut().lines()
                    .anyMatch(line -> line.contains(" DEBUG ") && line.contains(failed)));
        } finally {
            logging.setLogLevel(SessionExceptionHandler.class.getName(), null);
        }

        assertThat(output.getOut().lines()).noneMatch(line -> line.contains(" ERROR ") && line.contains(failed));
        assertThat(paths(id)).doesNotContain("cut.bin");
        try (Stream<Path> files = Files.walk(Path.of("build", "test-session-jobs"))) {
            assertThat(files.filter(file -> file.toString().endsWith(".upload"))).isEmpty();
        }
        assertThat(upload(id, "after.bin", new byte[] {1}).statusCode()).isEqualTo(201);
    }

    @Test
    void theFilesOfAnEndedSessionGet409WithTheReason() {
        UUID id = placeAndStart();
        rows.end(id, SessionEndReason.WORKER_LOST, Instant.now());
        await().atMost(PATIENCE).until(() -> !sessions.holds(id));

        HttpResponse<String> response = send(request("/internal/sessions/" + id + "/files").GET());

        assertThat(response.statusCode()).isEqualTo(409);
        assertThat((String) JsonPath.read(response.body(), "$.endReason")).isEqualTo("WORKER_LOST");
    }

    @Test
    void aFileCanBeReadWhileAnExecRuns() throws Exception {
        UUID id = placeAndStart();
        execOk(id, "shell", "echo ready > log");
        CompletableFuture<HttpResponse<String>> slow = execAsync(id, "sleep 5");
        await().atMost(PATIENCE).pollInterval(Duration.ofMillis(20)).until(() -> sessions.execsInLine(id) == 1);

        HttpResponse<byte[]> log = download(id, "log");

        assertThat(text(log)).isEqualTo("ready\n");
        assertThat(slow).isNotDone();
        assertThat(slow.get(30, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
    }

    // ---- helpers ----------------------------------------------------------------------------

    private HttpResponse<String> upload(UUID id, String path, byte[] content) {
        return send(request("/internal/sessions/" + id + "/files/" + path)
                .header("Content-Type", "application/octet-stream")
                .PUT(BodyPublishers.ofByteArray(content)));
    }

    /** Sent in chunks, with no Content-Length. */
    private HttpResponse<String> uploadStreamed(UUID id, String path, byte[] content) {
        return send(request("/internal/sessions/" + id + "/files/" + path)
                .header("Content-Type", "application/octet-stream")
                .PUT(BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(content))));
    }

    private HttpResponse<byte[]> download(UUID id, String path) {
        return send(request("/internal/sessions/" + id + "/files/" + path).GET(), BodyHandlers.ofByteArray());
    }

    private List<String> paths(UUID id) {
        HttpResponse<String> response = send(request("/internal/sessions/" + id + "/files").GET());
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JsonPath.read(response.body(), "$.files[*].path");
    }

    private static String text(HttpResponse<byte[]> response) {
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    /** As the API does: STARTING on the given worker. */
    private UUID place(String environment, String workerId, int idleTimeoutSec, int maxLifetimeSec) {
        Session row = new Session(
                account.id(),
                "test",
                UUID.randomUUID().toString(),
                environment,
                NetworkLevel.OFF,
                List.of(),
                "small",
                500,
                256,
                WORKSPACE_MB,
                PROCESSES,
                idleTimeoutSec,
                maxLifetimeSec,
                workerId);
        UUID id = rows.save(row).getId();
        placed.add(id);
        return id;
    }

    private UUID placeAndStart() {
        UUID id = place("python", WORKER_ID, 300, 600);
        startAndActivate(id);
        return id;
    }

    /** As the API does. */
    private String startAndActivate(UUID id) {
        HttpResponse<String> response = start(id);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        String containerId = json.readValue(response.body(), StartSessionResponse.class).containerId();
        assertThat(rows.activate(id, containerId, Instant.now())).isEqualTo(1);
        return containerId;
    }

    private HttpResponse<String> start(UUID id) {
        Session row = rows.findById(id).orElseThrow();
        return start(id, row.getWorkspaceMb(), row.getProcesses());
    }

    private HttpResponse<String> start(UUID id, int workspaceMb, int processes) {
        Session row = rows.findById(id).orElseThrow();
        return start(id, row.getNetwork(), row.getAllowedHosts(), workspaceMb, processes);
    }

    private HttpResponse<String> start(UUID id, NetworkLevel network, List<String> allowedHosts) {
        Session row = rows.findById(id).orElseThrow();
        return start(id, network, allowedHosts, row.getWorkspaceMb(), row.getProcesses());
    }

    private HttpResponse<String> start(
            UUID id, NetworkLevel network, List<String> allowedHosts, int workspaceMb, int processes) {
        Session row = rows.findById(id).orElseThrow();
        StartSessionRequest request = new StartSessionRequest(
                id,
                row.getEnvironment(),
                network,
                allowedHosts,
                row.getCpuMillicores(),
                row.getMemoryMb(),
                workspaceMb,
                processes,
                row.getIdleTimeoutSec(),
                row.getMaxLifetimeSec());
        return send(post("/internal/sessions", json.writeValueAsString(request)));
    }

    private HttpResponse<String> exec(UUID id, ExecRequest exec) {
        return send(execRequest(id, exec));
    }

    private ExecResult execOk(UUID id, String language, String code) {
        return resultOf(exec(id, new ExecRequest(language, code, null, 10)));
    }

    private ExecResult resultOf(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return json.readValue(response.body(), ExecResult.class);
    }

    private CompletableFuture<HttpResponse<String>> execAsync(UUID id, String shellCode) {
        return HTTP.sendAsync(
                execRequest(id, new ExecRequest("shell", shellCode, null, 10)).build(), BodyHandlers.ofString());
    }

    private HttpRequest.Builder execRequest(UUID id, ExecRequest exec) {
        return post("/internal/sessions/" + id + "/exec", json.writeValueAsString(exec));
    }

    private HttpResponse<String> delete(UUID id) {
        return send(request("/internal/sessions/" + id).DELETE());
    }

    private HttpRequest.Builder post(String path, String body) {
        return request(path).header("Content-Type", "application/json").POST(BodyPublishers.ofString(body));
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Authorization", "Bearer " + accessKey.value())
                .timeout(PATIENCE);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) {
        return send(request, BodyHandlers.ofString());
    }

    private static <T> HttpResponse<T> send(HttpRequest.Builder request, BodyHandler<T> body) {
        try {
            return HTTP.send(request.build(), body);
        } catch (Exception e) {
            throw new IllegalStateException("The request to the worker failed", e);
        }
    }

    private Session awaitEnded(UUID id) {
        await().atMost(PATIENCE)
                .pollInterval(Duration.ofMillis(100))
                .until(() -> rows.findById(id).orElseThrow().getStatus() == SessionStatus.ENDED);
        return rows.findById(id).orElseThrow();
    }

    /** Whether a process with exactly this command line runs in the container. */
    private boolean runs(String containerId, String command) {
        return Arrays.stream(docker.topContainerCmd(containerId).exec().getProcesses())
                .anyMatch(process -> process[process.length - 1].equals(command));
    }

    private List<Container> containersOfThisWorker() {
        return docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(WorkerIds.LABEL, WORKER_ID))
                .exec();
    }
}
