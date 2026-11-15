package io.gommage.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.dockerjava.api.DockerClient;
import io.gommage.sandbox.SandboxProperties.Language;
import io.gommage.sandbox.SandboxResult.Outcome;
import java.io.IOException;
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

    private static final SandboxProperties PROPERTIES = new SandboxProperties(
            JOBS_DIR,
            null,
            Map.of("python", new Language(
                    "sandbox-python", "main.py", List.of("sh", "-c", "exec python /job/main.py < /job/stdin"))),
            1024 * 1024,
            64,
            64,
            256);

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
        if (Files.exists(JOBS_DIR)) {
            try (Stream<Path> jobDirs = Files.list(JOBS_DIR)) {
                assertThat(jobDirs).as("job folders still present").isEmpty();
            }
        }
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
        JobSpec spec = new JobSpec(UUID.randomUUID(), "cobol", "DISPLAY 'HI'.", null, 500, 256, 10);

        assertThatThrownBy(() -> runner.run(spec)).isInstanceOf(SandboxException.class);
    }

    @Test
    void killStopsARunningJobLongBeforeItsTimeLimit() throws Exception {
        UUID jobId = UUID.randomUUID();
        CompletableFuture<SandboxResult> job = CompletableFuture.supplyAsync(() -> {
            try {
                return runner.run(new JobSpec(
                        jobId, "python", "import time\nprint('started')\ntime.sleep(60)", null, 500, 256, 60));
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
    void killOfAJobThatIsNotRunningHereReturnsFalse() {
        assertThat(runner.kill(UUID.randomUUID())).isFalse();
    }

    @Test
    void anInterruptedRunStillRemovesItsContainerAndFolder() throws Exception {
        UUID jobId = UUID.randomUUID();
        Thread job = new Thread(() -> {
            try {
                runner.run(new JobSpec(jobId, "python", "import time\ntime.sleep(60)", null, 500, 256, 60));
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
        assertThat(JOBS_DIR.resolve(jobId.toString())).doesNotExist();
    }

    @Test
    void cleanUpRemovesWhatAKilledProcessLeftBehind() throws Exception {
        // What is left when the process running a job dies: a container and a folder of files.
        UUID jobId = UUID.randomUUID();
        Path jobDir = Files.createDirectories(JOBS_DIR.resolve(jobId.toString()));
        Files.writeString(jobDir.resolve("main.py"), "print('never finished')");
        String containerId = docker.createContainerCmd("sandbox-python")
                .withCmd("sleep", "60")
                .withLabels(Map.of(DockerSandboxRunner.JOB_ID_LABEL, jobId.toString()))
                .exec()
                .getId();
        docker.startContainerCmd(containerId).exec();

        runner.cleanUp(jobId);

        assertThat(containersOf(jobId)).isZero();
        assertThat(jobDir).doesNotExist();
    }

    @Test
    void cleanUpOfAJobWithNothingLeftDoesNothing() {
        runner.cleanUp(UUID.randomUUID());
    }

    private static int containersOf(UUID jobId) {
        return docker.listContainersCmd()
                .withShowAll(true)
                .withLabelFilter(Map.of(DockerSandboxRunner.JOB_ID_LABEL, jobId.toString()))
                .exec()
                .size();
    }

    private static SandboxResult run(String code) throws SandboxException {
        return run(spec(code, null, 256, 10));
    }

    private static SandboxResult run(JobSpec spec) throws SandboxException {
        return runner.run(spec);
    }

    private static JobSpec spec(String code, String stdin, int memoryMb, int timeoutSec) {
        return new JobSpec(UUID.randomUUID(), "python", code, stdin, 500, memoryMb, timeoutSec);
    }
}
