package io.gommage.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import io.gommage.sandbox.SandboxProperties.Environment;
import io.gommage.sandbox.SandboxProperties.ExecKind;
import io.gommage.sandbox.SandboxResult.Outcome;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Runs real sessions in real containers. Needs a running Docker daemon and the sandbox-python
 * image, which the Gradle test task builds first.
 */
class DockerSessionSandboxTests {

    private static final String WORKER = "session-test-worker";

    /** Inside the project folder: Docker Desktop only mounts folders under the home directory. */
    private static final Path JOBS_DIR = Path.of("build", "test-session-jobs").toAbsolutePath();

    private static final SandboxProperties PROPERTIES = new SandboxProperties(
            JOBS_DIR,
            null,
            Map.of(),
            1024 * 1024,
            64,
            64,
            256,
            new SandboxProperties.Sessions(
                    Map.of("python", new Environment("sandbox-python", Map.of(
                            "python", new ExecKind("py", List.of("python")),
                            "shell", new ExecKind("sh", List.of("sh"))))),
                    16));

    private static DockerClient docker;
    private static DockerSessionSandbox sandbox;

    /** The sessions a test started, destroyed after it whatever happened. */
    private final List<UUID> started = new ArrayList<>();

    @BeforeAll
    static void connect() {
        docker = new SandboxConfiguration().dockerClient(PROPERTIES);
        sandbox = new DockerSessionSandbox(docker, PROPERTIES);
    }

    @AfterAll
    static void disconnect() throws IOException {
        docker.close();
    }

    @AfterEach
    void destroyAndCheckNothingIsLeft() throws IOException {
        started.forEach(sandbox::destroy);
        assertThat(docker.listContainersCmd()
                        .withShowAll(true)
                        .withLabelFilter(List.of(DockerSessionSandbox.SESSION_ID_LABEL))
                        .exec())
                .as("session containers still present")
                .isEmpty();
        assertThat(sessionFolders()).as("session folders still present").isEmpty();
    }

    // ---- what carries over --------------------------------------------------------------------

    @Test
    void aFileWrittenByOneExecIsThereForTheNext() throws Exception {
        UUID session = start();

        exec(session, "python", "open('notes.txt', 'w').write('hello')");
        SandboxResult result = exec(session, "python", "print(open('/workspace/notes.txt').read())");

        assertThat(result.stdout()).isEqualTo("hello\n");
    }

    @Test
    void aVariableIsNotThereForTheNextExec() throws Exception {
        UUID session = start();

        exec(session, "python", "x = 42");
        SandboxResult result = exec(session, "python", "print(x)");

        assertThat(result.outcome()).isEqualTo(Outcome.EXITED);
        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stderr()).contains("NameError");
    }

    @Test
    void pythonAndShellWorkOnTheSameFiles() throws Exception {
        UUID session = start();

        exec(session, "shell", "echo 'print(6 * 7)' > answer.py");
        SandboxResult shell = exec(session, "shell", "ls && python answer.py");

        assertThat(shell.exitCode()).isZero();
        assertThat(shell.stdout()).isEqualTo("answer.py\n42\n");
    }

    @Test
    void anExecCanReadStdin() throws Exception {
        UUID session = start();

        SandboxResult result = sandbox.exec(session, new ExecSpec(UUID.randomUUID(), "python", "print(input().upper())", "hi", 10));

        assertThat(result.stdout()).isEqualTo("HI\n");
    }

    @Test
    void stdoutStderrAndExitCodeAreReported() throws Exception {
        UUID session = start();

        SandboxResult result = exec(session, "shell", "echo out; echo err >&2; exit 3");

        assertThat(result.outcome()).isEqualTo(Outcome.EXITED);
        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(result.stdout()).isEqualTo("out\n");
        assertThat(result.stderr()).isEqualTo("err\n");
    }

    // ---- restrictions -------------------------------------------------------------------------

    @Test
    void onlyWorkspaceAndTmpCanBeWrittenTo() throws Exception {
        UUID session = start();

        SandboxResult result = exec(session, "shell", """
                id -u
                pwd
                touch /workspace/a && echo workspace-ok
                touch /tmp/a && echo tmp-ok
                touch /etc/a 2>/dev/null || echo etc-refused
                touch /exec/a 2>/dev/null || echo exec-refused
                """);

        assertThat(result.stdout()).isEqualTo("65534\n/workspace\nworkspace-ok\ntmp-ok\netc-refused\nexec-refused\n");
    }

    @Test
    void theWorkspaceCannotGrowPastItsSize() throws Exception {
        UUID session = start();

        SandboxResult result = exec(session, "shell", "dd if=/dev/zero of=big bs=1M count=32 2>/dev/null; du -m big | cut -f1");

        assertThat(result.stdout().strip()).isEqualTo("16");
    }

    @Test
    void theSessionHasNoNetwork() throws Exception {
        UUID session = start();

        SandboxResult result = exec(session, "python", """
                import socket
                try:
                    socket.create_connection(('1.1.1.1', 53), timeout=2)
                    print('connected')
                except OSError:
                    print('no network')
                """);

        assertThat(result.stdout()).isEqualTo("no network\n");
    }

    @Test
    void outputOverTheLimitIsCut() throws Exception {
        UUID session = start();

        SandboxResult result = exec(session, "shell", "yes | head -c 3000000");

        assertThat(result.outputTruncated()).isTrue();
        assertThat(result.stdout()).hasSize(1024 * 1024);
    }

    // ---- ends of an exec ----------------------------------------------------------------------

    @Test
    void anExecThatRunsTooLongIsKilledAndTheSessionGoesOn() throws Exception {
        UUID session = start();

        SandboxResult result = sandbox.exec(
                session, new ExecSpec(UUID.randomUUID(), "shell", "echo started; sleep 30 & sleep 30", null, 1));

        assertThat(result.outcome()).isEqualTo(Outcome.TIMED_OUT);
        assertThat(result.stdout()).isEqualTo("started\n");
        assertThat(result.durationMs()).isLessThan(5_000);
        // Everything the exec started is gone, and the session still works.
        SandboxResult left = exec(
                session, "shell", "for f in /proc/[0-9]*/cmdline; do tr '\\0' ' ' < $f; echo; done | grep -c '^sleep 30'");
        assertThat(left.stdout()).as("processes still running from the exec").isEqualTo("0\n");
        assertThat(exec(session, "shell", "echo still-here").stdout()).isEqualTo("still-here\n");
    }

    @Test
    void anExecThatUsesTooMuchMemoryIsKilledAndTheSessionGoesOn() throws Exception {
        UUID session = start(64);

        SandboxResult result = exec(session, "python", "x = b'x' * (200 * 1024 * 1024)");

        assertThat(result.outcome()).as("exit code %s", result.exitCode()).isEqualTo(Outcome.OOM_KILLED);
        assertThat(exec(session, "shell", "echo still-here").stdout()).isEqualTo("still-here\n");
    }

    @Test
    void aProcessLeftInTheBackgroundDoesNotHoldTheExecOpen() throws Exception {
        UUID session = start();

        SandboxResult result = exec(session, "shell", "sleep 30 & echo done");

        assertThat(result.outcome()).isEqualTo(Outcome.EXITED);
        assertThat(result.stdout()).isEqualTo("done\n");
        assertThat(result.durationMs()).isLessThan(5_000);
    }

    @Test
    void theListenerGetsTheOutputWhileTheExecRuns() throws Exception {
        UUID session = start();
        StringBuilder seen = new StringBuilder();

        SandboxResult result = sandbox.exec(
                session,
                new ExecSpec(UUID.randomUUID(), "shell", "echo one; echo two >&2", null, 10),
                (stream, data) -> {
                    synchronized (seen) {
                        seen.append(stream).append(':').append(new String(data)).append('|');
                    }
                });

        assertThat(result.stdout()).isEqualTo("one\n");
        assertThat(seen.toString()).contains("STDOUT:one\n", "STDERR:two\n");
    }

    @Test
    void anUnknownExecKindIsASandboxError() throws Exception {
        UUID session = start();

        assertThatThrownBy(() -> exec(session, "ruby", "puts 1"))
                .isInstanceOf(SandboxException.class)
                .isNotInstanceOf(SessionGoneException.class)
                .hasMessageContaining("ruby");
    }

    // ---- ends of a session --------------------------------------------------------------------

    @Test
    void aSessionRemovesItselfAtTheEndOfItsLifetime() throws Exception {
        UUID session = UUID.randomUUID();
        started.add(session);
        sandbox.start(new SessionSpec(session, WORKER, "python", 500, 128, 3));
        assertThat(sandbox.isRunning(session)).isTrue();

        await().atMost(Duration.ofSeconds(20)).until(() -> containersOf(session) == 0);

        assertThat(sandbox.isRunning(session)).isFalse();
        assertThatThrownBy(() -> exec(session, "shell", "echo hi")).isInstanceOf(SessionGoneException.class);
    }

    @Test
    void destroyStopsARunningExecAndRemovesEverything() throws Exception {
        UUID session = start();
        Thread exec = Thread.ofVirtual().start(() -> {
            try {
                exec(session, "shell", "sleep 30");
            } catch (SandboxException e) {
                // Expected: the session goes away under it.
            }
        });
        Thread.sleep(500);

        sandbox.destroy(session);

        assertThat(containersOf(session)).isZero();
        exec.join(Duration.ofSeconds(10));
        assertThat(exec.isAlive()).isFalse();
    }

    @Test
    void anExecInASessionThatIsNotRunningHereIsASandboxError() {
        assertThatThrownBy(() -> exec(UUID.randomUUID(), "shell", "echo hi"))
                .isInstanceOf(SandboxException.class)
                .hasMessageContaining("not running here");
    }

    @Test
    void anUnknownEnvironmentIsASandboxErrorAndLeavesNothing() {
        UUID session = UUID.randomUUID();
        started.add(session);

        assertThatThrownBy(() -> sandbox.start(new SessionSpec(session, WORKER, "cobol", 500, 128, 60)))
                .isInstanceOf(SandboxException.class)
                .hasMessageContaining("cobol");
    }

    @Test
    void removeLeftoversRemovesOnlyThatWorkersSessions() throws Exception {
        UUID mine = start();
        UUID someoneElses = UUID.randomUUID();
        started.add(someoneElses);
        sandbox.start(new SessionSpec(someoneElses, "another-worker", "python", 500, 128, 60));

        assertThat(sandbox.removeLeftovers(WORKER)).containsExactly(mine);

        assertThat(containersOf(mine)).isZero();
        assertThat(containersOf(someoneElses)).isEqualTo(1);
        assertThat(sessionFolders()).containsExactly(someoneElses.toString());
    }

    @Test
    void removeLeftoversLeavesTheJobContainersOfThatWorkerAlone() {
        // Job containers carry the worker's id too. The job runner removes those.
        String job = docker.createContainerCmd("sandbox-python")
                .withCmd("sleep", "60")
                .withLabels(Map.of(DockerSandboxRunner.JOB_ID_LABEL, UUID.randomUUID().toString(), WorkerIds.LABEL, WORKER))
                .exec()
                .getId();
        try {
            assertThat(sandbox.removeLeftovers(WORKER)).isEmpty();

            assertThat(docker.listContainersCmd().withShowAll(true).withIdFilter(List.of(job)).exec()).hasSize(1);
        } finally {
            docker.removeContainerCmd(job).withForce(true).exec();
        }
    }

    @Test
    void removeLeftoversAlsoRemovesTheFolderOfASessionWhoseContainerIsGone() throws Exception {
        UUID session = UUID.randomUUID();
        started.add(session);
        String containerId = sandbox.start(new SessionSpec(session, WORKER, "python", 500, 128, 120));
        // What a container that removed itself at the end of its lifetime, while its worker was
        // down, leaves behind: the folder on the host, and nothing in Docker.
        docker.removeContainerCmd(containerId).withForce(true).exec();

        // The worker starts again, with a new sandbox that knows nothing of the session.
        DockerSessionSandbox restarted = new DockerSessionSandbox(docker, PROPERTIES);

        assertThat(restarted.removeLeftovers(WORKER)).isEmpty();
        assertThat(sessionFolders()).isEmpty();
    }

    @Test
    void aWorkerIdThatIsNotAPlainNameIsRefused() {
        UUID session = UUID.randomUUID();
        started.add(session);

        assertThatThrownBy(() -> sandbox.start(new SessionSpec(session, "../escape", "python", 500, 128, 60)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sandbox.removeLeftovers("")).isInstanceOf(IllegalArgumentException.class);
        assertThat(containersOf(session)).isZero();
    }

    // ---- helpers ----------------------------------------------------------------------------

    private UUID start() throws SandboxException {
        return start(128);
    }

    private UUID start(int memoryMb) throws SandboxException {
        UUID session = UUID.randomUUID();
        started.add(session);
        sandbox.start(new SessionSpec(session, WORKER, "python", 500, memoryMb, 120));
        return session;
    }

    private static SandboxResult exec(UUID session, String kind, String code) throws SandboxException {
        return sandbox.exec(session, new ExecSpec(UUID.randomUUID(), kind, code, null, 10));
    }

    /** The names of the session folders on the host, wherever they are under the sessions folder. */
    private static List<String> sessionFolders() throws IOException {
        Path sessionsDir = JOBS_DIR.resolve("sessions");
        if (!Files.exists(sessionsDir)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(sessionsDir)) {
            return paths.filter(Files::isDirectory)
                    .map(path -> path.getFileName().toString())
                    .filter(DockerSessionSandboxTests::isUuid)
                    .toList();
        }
    }

    private static boolean isUuid(String name) {
        try {
            UUID.fromString(name);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static int containersOf(UUID session) {
        return docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(DockerSessionSandbox.SESSION_ID_LABEL, session.toString()))
                .exec()
                .size();
    }
}
