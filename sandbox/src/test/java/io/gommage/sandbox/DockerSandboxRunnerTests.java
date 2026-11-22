package io.gommage.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.model.Container;
import io.gommage.sandbox.SandboxProperties.Language;
import io.gommage.sandbox.SandboxResult.Outcome;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Runs real jobs in real containers. Needs a running Docker daemon and the sandbox-python image,
 * which the Gradle test task builds first.
 */
class DockerSandboxRunnerTests {

    /**
     * Inside the project folder, not the system temp folder: Docker Desktop only mounts folders
     * under the home directory.
     */
    private static final Path JOBS_DIR = Path.of("build", "test-jobs").toAbsolutePath();

    private static final String WORKER = "job-test-worker";

    private static final SandboxProperties PROPERTIES = new SandboxProperties(
            JOBS_DIR,
            null,
            Map.of("python", new Language(
                    "sandbox-python", "main.py", List.of("sh", "-c", "exec python /job/main.py < /job/stdin"))),
            1024 * 1024,
            64,
            64,
            256,
            new SandboxProperties.Sessions(Map.of(), 64));

    private static DockerClient docker;
    private static DockerSandboxRunner runner;

    @BeforeAll
    static void connect() {
        docker = new SandboxConfiguration().dockerClient(PROPERTIES);
        runner = new DockerSandboxRunner(docker, PROPERTIES);
    }

    @AfterAll
    static void disconnect() throws IOException {
        docker.close();
    }

    @AfterEach
    void nothingIsLeftBehind() throws IOException {
        assertThat(docker.listContainersCmd()
                        .withShowAll(true)
                        .withLabelFilter(List.of(DockerSandboxRunner.JOB_ID_LABEL))
                        .exec())
                .as("job containers still present")
                .isEmpty();
        assertThat(jobFolders()).as("job folders still present").isEmpty();
    }

    @Test
    void returnsWhatTheCodePrints() throws Exception {
        SandboxResult result = run("print('hello')");

        assertThat(result.outcome()).isEqualTo(Outcome.EXITED);
        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).isEqualTo("hello\n");
        assertThat(result.stderr()).isEmpty();
        assertThat(result.outputTruncated()).isFalse();
    }

    @Test
    void keepsStdoutAndStderrApartAndReportsTheExitCode() throws Exception {
        SandboxResult result = run("""
                import sys
                print('to stdout')
                print('to stderr', file=sys.stderr)
                sys.exit(3)
                """);

        assertThat(result.outcome()).isEqualTo(Outcome.EXITED);
        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(result.stdout()).isEqualTo("to stdout\n");
        assertThat(result.stderr()).isEqualTo("to stderr\n");
    }

    @Test
    void anUncaughtErrorEndsWithExitCodeOneAndATraceback() throws Exception {
        SandboxResult result = run("raise ValueError('boom')");

        assertThat(result.exitCode()).isEqualTo(1);
        assertThat(result.stderr()).contains("ValueError: boom");
    }

    @Test
    void theCodeCanReadStdin() throws Exception {
        SandboxResult result = run(spec("print(input().upper())", "hello\n", 256, 10));

        assertThat(result.stdout()).isEqualTo("HELLO\n");
    }

    @Test
    void aJobThatRunsTooLongIsKilledAtItsTimeLimit() throws Exception {
        SandboxResult result = run(spec("print('started')\nwhile True: pass", null, 256, 1));

        assertThat(result.outcome()).isEqualTo(Outcome.TIMED_OUT);
        assertThat(result.stdout()).isEqualTo("started\n");
        assertThat(result.durationMs()).isBetween(1000L, 3000L);
    }

    @Test
    void aJobThatUsesTooMuchMemoryIsKilled() throws Exception {
        SandboxResult result = run(spec("data = b'x' * (200 * 1024 * 1024)\nprint(len(data))", null, 32, 10));

        assertThat(result.outcome()).as("result: %s", result).isEqualTo(Outcome.OOM_KILLED);
        assertThat(result.exitCode()).isEqualTo(137);
        assertThat(result.stdout()).isEmpty();
    }

    @Test
    void outputOverTheLimitIsCut() throws Exception {
        SandboxResult result = run("""
                line = 'x' * 1023
                for _ in range(3000):
                    print(line)
                """);

        assertThat(result.outcome()).isEqualTo(Outcome.EXITED);
        assertThat(result.outputTruncated()).isTrue();
        assertThat(result.stdout()).hasSize(1024 * 1024);
    }

    @Test
    void aForkBombIsContainedAndKilledAtTheTimeLimit() throws Exception {
        SandboxResult result = run(spec("""
                import os
                while True:
                    try:
                        os.fork()
                    except OSError:
                        pass
                """, null, 256, 2));

        assertThat(result.outcome()).isEqualTo(Outcome.TIMED_OUT);
    }

    @Test
    void theJobHasNoNetwork() throws Exception {
        SandboxResult result = run("""
                import socket
                try:
                    socket.create_connection(('1.1.1.1', 53), timeout=3)
                    print('connected')
                except OSError as e:
                    print('blocked')
                """);

        assertThat(result.stdout()).isEqualTo("blocked\n");
    }

    @Test
    void theJobRunsAsAnUnprivilegedUserAndCanOnlyWriteToTmp() throws Exception {
        SandboxResult result = run("""
                import os
                print('uid', os.getuid())
                for path in ['/tmp/a', '/job/a', '/home/a', '/a']:
                    try:
                        open(path, 'w').close()
                        print(path, 'writable')
                    except OSError:
                        print(path, 'read-only')
                """);

        assertThat(result.stdout().lines())
                .containsExactly("uid 65534", "/tmp/a writable", "/job/a read-only", "/home/a read-only", "/a read-only");
    }

    @Test
    void anUnknownLanguageIsASandboxError() {
        JobSpec spec = new JobSpec(UUID.randomUUID(), WORKER, "cobol", "DISPLAY 'HI'.", null, 500, 256, 10);

        assertThatThrownBy(() -> runner.run(spec)).isInstanceOf(SandboxException.class);
    }

    @Test
    void killStopsARunningJobLongBeforeItsTimeLimit() throws Exception {
        UUID jobId = UUID.randomUUID();
        CompletableFuture<SandboxResult> job = CompletableFuture.supplyAsync(() -> {
            try {
                return runner.run(new JobSpec(
                        jobId, WORKER, "python", "import time\nprint('started')\ntime.sleep(60)", null, 500, 256, 60));
            } catch (SandboxException e) {
                throw new CompletionException(e);
            }
        });
        while (containersOf(jobId) == 0) {
            Thread.sleep(50);
        }

        assertThat(runner.kill(jobId)).isTrue();

        SandboxResult result = job.get(15, TimeUnit.SECONDS);
        assertThat(result.outcome()).isEqualTo(Outcome.CANCELLED);
        assertThat(result.durationMs()).isLessThan(15_000);
    }

    @Test
    void aJobsContainerStopsItselfALittleAfterItsTimeLimitEvenWithoutItsWorker() throws Exception {
        UUID jobId = UUID.randomUUID();
        CompletableFuture<SandboxResult> job = CompletableFuture.supplyAsync(() -> {
            try {
                return runner.run(new JobSpec(jobId, WORKER, "python", "import time\ntime.sleep(60)", null, 500, 256, 30));
            } catch (SandboxException e) {
                throw new CompletionException(e);
            }
        });
        String containerId = null;
        while (containerId == null || !isRunning(containerId)) {
            Thread.sleep(50);
            containerId = containerIdOf(jobId);
        }
        try {
            InspectContainerResponse container = docker.inspectContainerCmd(containerId).exec();
            // 30 seconds for the job, then 10 more before its container stops by itself.
            assertThat(container.getConfig().getCmd())
                    .containsExactly("timeout", "-s", "KILL", "40", "sh", "-c", "exec python /job/main.py < /job/stdin");
            assertThat(container.getHostConfig().getInit()).isTrue();
        } finally {
            runner.kill(jobId);
            job.get(15, TimeUnit.SECONDS);
        }
    }

    @Test
    void killOfAJobThatIsNotRunningHereReturnsFalse() {
        assertThat(runner.kill(UUID.randomUUID())).isFalse();
    }

    @Test
    void anInterruptedRunStillRemovesItsContainerAndFolder() throws Exception {
        UUID jobId = UUID.randomUUID();
        Thread job = new Thread(() -> {
            try {
                runner.run(new JobSpec(jobId, WORKER, "python", "import time\ntime.sleep(60)", null, 500, 256, 60));
            } catch (SandboxException e) {
                // expected: the thread is interrupted below
            }
        });
        job.start();
        while (containersOf(jobId) == 0) {
            Thread.sleep(50);
        }

        job.interrupt();
        job.join(15_000);

        assertThat(job.isAlive()).isFalse();
        assertThat(containersOf(jobId)).isZero();
        assertThat(jobFolder(WORKER, jobId)).doesNotExist();
    }

    // ---- what a worker leaves behind -----------------------------------------------------------

    @Test
    void aJobsContainerAndFolderCarryTheIdOfItsWorker() throws Exception {
        UUID jobId = UUID.randomUUID();
        CompletableFuture<SandboxResult> job = CompletableFuture.supplyAsync(() -> {
            try {
                return runner.run(new JobSpec(jobId, WORKER, "python", "import time\ntime.sleep(60)", null, 500, 256, 60));
            } catch (SandboxException e) {
                throw new CompletionException(e);
            }
        });
        while (containersOf(jobId) == 0) {
            Thread.sleep(50);
        }
        try {
            Container container = docker.listContainersCmd()
                    .withShowAll(true)
                    .withLabelFilter(Map.of(DockerSandboxRunner.JOB_ID_LABEL, jobId.toString()))
                    .exec()
                    .getFirst();
            assertThat(container.getLabels()).containsEntry(WorkerIds.LABEL, WORKER);
            assertThat(jobFolder(WORKER, jobId).resolve("main.py")).isRegularFile();
        } finally {
            runner.kill(jobId);
            job.get(15, TimeUnit.SECONDS);
        }
    }

    @Test
    void removeLeftoversRemovesEverythingOfThatWorkerAndNothingElse() throws Exception {
        // What a worker that died leaves: a container that may still be running, and folders of
        // files, also of jobs whose containers are gone already.
        UUID mine = UUID.randomUUID();
        leftoverContainer(Map.of(DockerSandboxRunner.JOB_ID_LABEL, mine.toString(), WorkerIds.LABEL, WORKER));
        leftoverFolder(WORKER, mine);
        UUID containerGone = UUID.randomUUID();
        leftoverFolder(WORKER, containerGone);
        // Another worker's job, and a session of this worker: neither is this runner's to remove.
        UUID someoneElses = UUID.randomUUID();
        leftoverContainer(Map.of(DockerSandboxRunner.JOB_ID_LABEL, someoneElses.toString(), WorkerIds.LABEL, "another-worker"));
        leftoverFolder("another-worker", someoneElses);
        String session = leftoverContainer(
                Map.of(DockerSessionSandbox.SESSION_ID_LABEL, UUID.randomUUID().toString(), WorkerIds.LABEL, WORKER));
        try {
            assertThat(runner.removeLeftovers(WORKER)).containsExactly(mine);

            assertThat(containersOf(mine)).isZero();
            assertThat(containersOf(someoneElses)).isEqualTo(1);
            assertThat(docker.inspectContainerCmd(session).exec().getState().getRunning()).isTrue();
            assertThat(jobFolders()).containsExactly(jobFolder("another-worker", someoneElses));
        } finally {
            runner.removeLeftovers("another-worker");
            docker.removeContainerCmd(session).withForce(true).exec();
        }
    }

    @Test
    void removeLeftoversOfAWorkerWithNothingLeftDoesNothing() {
        assertThat(runner.removeLeftovers("nothing-left")).isEmpty();
    }

    @Test
    void aWorkerIdThatIsNotAPlainNameIsRefused() {
        JobSpec escaping = new JobSpec(UUID.randomUUID(), "../escape", "python", "print(1)", null, 500, 256, 10);

        assertThatThrownBy(() -> runner.run(escaping)).isInstanceOf(IllegalArgumentException.class);
        // ".." would make the worker's folder the jobs folder itself, with every worker's files in it.
        assertThatThrownBy(() -> runner.removeLeftovers("..")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> runner.removeLeftovers("")).isInstanceOf(IllegalArgumentException.class);
        assertThat(JOBS_DIR.resolve("escape")).doesNotExist();
    }

    // ---- live output ---------------------------------------------------------------------------

    @Test
    void theListenerGetsOutputWhileTheJobIsStillRunning() throws Exception {
        RecordingListener listener = new RecordingListener();
        CompletableFuture<SandboxResult> job = CompletableFuture.supplyAsync(() -> {
            try {
                return runner.run(spec("import time\nprint('first')\ntime.sleep(3)\nprint('second')", null, 256, 10), listener);
            } catch (SandboxException e) {
                throw new CompletionException(e);
            }
        });

        listener.firstPiece.get(10, TimeUnit.SECONDS);
        assertThat(job).as("the job when its first output arrived").isNotDone();
        assertThat(listener.text(StdStream.STDOUT)).isEqualTo("first\n");

        SandboxResult result = job.get(15, TimeUnit.SECONDS);
        assertThat(result.stdout()).isEqualTo("first\nsecond\n");
        assertThat(listener.text(StdStream.STDOUT)).isEqualTo(result.stdout());
    }

    @Test
    void theListenerIsToldWhichStreamAPieceCameFrom() throws Exception {
        RecordingListener listener = new RecordingListener();

        runner.run(spec("import sys\nprint('to stdout')\nprint('to stderr', file=sys.stderr)", null, 256, 10), listener);

        assertThat(listener.text(StdStream.STDOUT)).isEqualTo("to stdout\n");
        assertThat(listener.text(StdStream.STDERR)).isEqualTo("to stderr\n");
    }

    @Test
    void theListenerGetsNothingPastTheOutputLimit() throws Exception {
        RecordingListener listener = new RecordingListener();

        SandboxResult result = runner.run(
                spec("line = 'x' * 1023\nfor _ in range(3000):\n    print(line)", null, 256, 10), listener);

        assertThat(result.outputTruncated()).isTrue();
        assertThat(listener.text(StdStream.STDOUT)).hasSize(1024 * 1024).isEqualTo(result.stdout());
    }

    @Test
    void aListenerThatFailsDoesNotFailTheJob() throws Exception {
        SandboxResult result = runner.run(spec("print('hello')", null, 256, 10), (stream, data) -> {
            throw new IllegalStateException("listener is broken");
        });

        assertThat(result.outcome()).isEqualTo(Outcome.EXITED);
        assertThat(result.exitCode()).isZero();
        assertThat(result.stdout()).isEqualTo("hello\n");
    }

    /** Keeps what it is given, per stream, and reports when the first piece has arrived. */
    private static final class RecordingListener implements OutputListener {

        final CompletableFuture<Void> firstPiece = new CompletableFuture<>();
        private final Map<StdStream, ByteArrayOutputStream> pieces = Map.of(
                StdStream.STDOUT, new ByteArrayOutputStream(), StdStream.STDERR, new ByteArrayOutputStream());

        @Override
        public synchronized void onOutput(StdStream stream, byte[] data) {
            pieces.get(stream).writeBytes(data);
            firstPiece.complete(null);
        }

        synchronized String text(StdStream stream) {
            return pieces.get(stream).toString(StandardCharsets.UTF_8);
        }
    }

    private static int containersOf(UUID jobId) {
        return docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(DockerSandboxRunner.JOB_ID_LABEL, jobId.toString()))
                .exec()
                .size();
    }

    /** The id of the job's container, or null while it has none. */
    private static String containerIdOf(UUID jobId) {
        return docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(DockerSandboxRunner.JOB_ID_LABEL, jobId.toString()))
                .exec()
                .stream()
                .map(Container::getId)
                .findFirst()
                .orElse(null);
    }

    private static boolean isRunning(String containerId) {
        return Boolean.TRUE.equals(docker.inspectContainerCmd(containerId).exec().getState().getRunning());
    }

    /** Where the runner puts a job's folder. */
    private static Path jobFolder(String workerId, UUID jobId) {
        return JOBS_DIR.resolve("jobs").resolve(workerId).resolve(jobId.toString());
    }

    /** Every job folder there is, of any worker. */
    private static List<Path> jobFolders() throws IOException {
        Path jobsDir = JOBS_DIR.resolve("jobs");
        if (!Files.exists(jobsDir)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(jobsDir)) {
            return paths.filter(Files::isDirectory)
                    .filter(path -> isUuid(path.getFileName().toString()))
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

    /** A running container with the given labels, as a worker that died leaves it. */
    private static String leftoverContainer(Map<String, String> labels) {
        String containerId = docker.createContainerCmd("sandbox-python")
                .withCmd("sleep", "60")
                .withLabels(labels)
                .exec()
                .getId();
        docker.startContainerCmd(containerId).exec();
        return containerId;
    }

    /** A job folder with code in it, as a worker that died leaves it. */
    private static void leftoverFolder(String workerId, UUID jobId) throws IOException {
        Path dir = Files.createDirectories(jobFolder(workerId, jobId));
        Files.writeString(dir.resolve("main.py"), "print('never finished')");
    }

    private static SandboxResult run(String code) throws SandboxException {
        return run(spec(code, null, 256, 10));
    }

    private static SandboxResult run(JobSpec spec) throws SandboxException {
        return runner.run(spec);
    }

    private static JobSpec spec(String code, String stdin, int memoryMb, int timeoutSec) {
        return new JobSpec(UUID.randomUUID(), WORKER, "python", code, stdin, 500, memoryMb, timeoutSec);
    }
}
