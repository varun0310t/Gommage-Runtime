package io.gommage.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.awaitility.Awaitility.await;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.HostConfig;
import io.gommage.common.session.InvalidWorkspacePathException;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import io.gommage.sandbox.SandboxProperties.Environment;
import io.gommage.sandbox.SandboxProperties.ExecKind;
import io.gommage.sandbox.SandboxResult.Outcome;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Needs Docker and the sandbox-python image, which the Gradle test task builds first. */
class DockerSessionSandboxTests {

    private static final String WORKER = "session-test-worker";

    private static final int WORKSPACE_MB = 16;
    private static final int PROCESSES = 64;

    /** More than the workspace has room for. */
    private static final long MAX_UPLOAD = 64L * 1024 * 1024;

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
                            "shell", new ExecKind("sh", List.of("sh")))))));

    private static DockerClient docker;
    private static DockerSessionSandbox sandbox;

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
        UUID session = start(128, 24, PROCESSES);

        SandboxResult result = exec(session, "shell", "dd if=/dev/zero of=big bs=1M count=32 2>/dev/null; du -m big | cut -f1");

        assertThat(result.stdout().strip()).isEqualTo("24");
    }

    @Test
    void aSessionCannotStartMoreProcessesThanItsLimit() throws Exception {
        UUID session = start(128, WORKSPACE_MB, 16);

        SandboxResult result = exec(session, "python", """
                import subprocess
                started, refused = [], 0
                for _ in range(32):
                    try:
                        started.append(subprocess.Popen(['sleep', '10']))
                    except OSError:
                        refused += 1
                for process in started:
                    process.kill()
                print(len(started) < 16, refused > 0)
                """);

        assertThat(result.stdout()).as(result.stderr()).isEqualTo("True True\n");
    }

    @Test
    void theContainerGetsTheMemoryOfItsProgramsAndItsWorkspaceTogether() throws Exception {
        UUID session = UUID.randomUUID();
        started.add(session);

        String containerId = sandbox.start(new SessionSpec(session, WORKER, "python", 750, 96, 24, 32, 120));

        HostConfig host = docker.inspectContainerCmd(containerId).exec().getHostConfig();
        assertThat(host.getMemory()).isEqualTo(120L * 1024 * 1024);
        assertThat(host.getMemorySwap()).isEqualTo(120L * 1024 * 1024);
        assertThat(host.getNanoCPUs()).isEqualTo(750_000_000L);
        assertThat(host.getPidsLimit()).isEqualTo(32L);
        assertThat(host.getTmpFs()).containsEntry("/workspace", "rw,size=24m,uid=65534,gid=65534,mode=0755");
    }

    @Test
    void aFullWorkspaceLeavesTheProgramsTheirMemory() throws Exception {
        UUID session = start(96, 48, PROCESSES);
        exec(session, "shell", "dd if=/dev/zero of=big bs=1M count=46 2>/dev/null");

        // 46 MB of files and 50 MB of data: more than the 96 MB the programs have on their own.
        SandboxResult result = exec(session, "python", "x = b'x' * (50 * 1024 * 1024); print('fits')");

        assertThat(result.outcome()).isEqualTo(Outcome.EXITED);
        assertThat(result.exitCode()).as(result.stderr()).isZero();
        assertThat(result.stdout()).isEqualTo("fits\n");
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
        sandbox.start(spec(session, WORKER, "python", 3));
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

        assertThatThrownBy(() -> sandbox.start(spec(session, WORKER, "cobol", 60)))
                .isInstanceOf(SandboxException.class)
                .hasMessageContaining("cobol");
    }

    @Test
    void removeLeftoversRemovesOnlyThatWorkersSessions() throws Exception {
        UUID mine = start();
        UUID someoneElses = UUID.randomUUID();
        started.add(someoneElses);
        sandbox.start(spec(someoneElses, "another-worker", "python", 60));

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
        String containerId = sandbox.start(spec(session, WORKER, "python", 120));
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

        assertThatThrownBy(() -> sandbox.start(spec(session, "../escape", "python", 60)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sandbox.removeLeftovers("")).isInstanceOf(IllegalArgumentException.class);
        assertThat(containersOf(session)).isZero();
    }

    // ---- files in /workspace ----------------------------------------------------------------

    @Test
    void aListingShowsFilesFoldersAndLinksWithTheirSizes() throws Exception {
        UUID session = start();
        assertThat(sandbox.listFiles(session).files()).isEmpty();

        exec(session, "shell", "mkdir -p data && printf hello > data/a.txt && ln -s data/a.txt link");
        WorkspaceListing listing = sandbox.listFiles(session);

        assertThat(listing.truncated()).isFalse();
        assertThat(listing.files())
                .extracting(WorkspaceFile::path, WorkspaceFile::type)
                .containsExactly(
                        tuple("data", WorkspaceFile.Type.FOLDER),
                        tuple("data/a.txt", WorkspaceFile.Type.FILE),
                        tuple("link", WorkspaceFile.Type.LINK));
        WorkspaceFile file = listing.files().get(1);
        assertThat(file.size()).isEqualTo(5);
        assertThat(file.modifiedAt()).isBetween(Instant.now().minusSeconds(60), Instant.now().plusSeconds(60));
    }

    @Test
    void aListingOfVeryManyFilesIsCutAtItsLimit() throws Exception {
        UUID session = start();
        exec(session, "shell", "for i in $(seq 1 1005); do : > f$i; done");

        WorkspaceListing listing = sandbox.listFiles(session);

        assertThat(listing.files()).hasSize(WorkspaceListing.MAX_ENTRIES);
        assertThat(listing.truncated()).isTrue();
    }

    @Test
    void aBinaryFileGoesInAndComesBackByteForByte() throws Exception {
        UUID session = start();
        // Three times the output limit of an exec, which a file read does not have.
        byte[] content = new byte[3 * 1024 * 1024];
        new Random(42).nextBytes(content);

        assertThat(sandbox.writeFile(session, "data/blob.bin", new ByteArrayInputStream(content), MAX_UPLOAD))
                .isEqualTo(content.length);
        assertThat(sandbox.fileInfo(session, "data/blob.bin").size()).isEqualTo(content.length);
        ByteArrayOutputStream read = new ByteArrayOutputStream();
        assertThat(sandbox.readFile(session, "data/blob.bin", read)).isEqualTo(content.length);

        assertThat(read.toByteArray()).isEqualTo(content);
        // And the code in the session sees the same bytes.
        assertThat(exec(session, "shell", "sha256sum data/blob.bin | cut -d' ' -f1").stdout().strip())
                .isEqualTo(sha256(content));
    }

    @Test
    void anUploadReplacesTheFileThatIsThereAndLeavesNothingElse() throws Exception {
        UUID session = start();

        write(session, "notes.txt", "one");
        write(session, "notes.txt", "two");

        assertThat(read(session, "notes.txt")).isEqualTo("two");
        assertThat(sandbox.listFiles(session).files()).extracting(WorkspaceFile::path).containsExactly("notes.txt");
    }

    @Test
    void whatIsNotAFileCannotBeRead() throws Exception {
        UUID session = start();
        exec(session, "shell", "mkdir folder && mkfifo pipe");

        assertThatThrownBy(() -> sandbox.fileInfo(session, "missing.txt"))
                .isInstanceOf(WorkspaceFileNotFoundException.class)
                .hasMessage("There is no file missing.txt in /workspace");
        assertThatThrownBy(() -> sandbox.fileInfo(session, "folder"))
                .isInstanceOf(WorkspaceFileNotFoundException.class)
                .hasMessage("folder is a folder, not a file");
        assertThatThrownBy(() -> sandbox.fileInfo(session, "pipe"))
                .isInstanceOf(WorkspaceFileNotFoundException.class)
                .hasMessage("pipe is a named pipe, not a file");
        assertThatThrownBy(() -> read(session, "missing.txt"))
                .isInstanceOf(WorkspaceFileNotFoundException.class)
                .hasMessage("There is no file missing.txt in /workspace");
        assertThatThrownBy(() -> read(session, "folder"))
                .isInstanceOf(WorkspaceFileNotFoundException.class)
                .hasMessage("folder is a folder, not a file");
    }

    @Test
    void aPathThatCouldLeaveTheWorkspaceIsRefused() throws Exception {
        UUID session = start();

        for (String path : List.of("../etc/passwd", "/etc/passwd", "data/../../etc/passwd")) {
            assertThatThrownBy(() -> read(session, path)).isInstanceOf(InvalidWorkspacePathException.class);
            assertThatThrownBy(() -> write(session, path, "x")).isInstanceOf(InvalidWorkspacePathException.class);
        }
    }

    @Test
    void aLinkCanOnlyReachTheContainersOwnFiles() throws Exception {
        UUID session = start();
        exec(session, "shell", "ln -s /etc/hostname hostname");

        String containerHostname = exec(session, "shell", "cat /etc/hostname").stdout();

        assertThat(read(session, "hostname")).isEqualTo(containerHostname);
        Path hostHostname = Path.of("/etc/hostname");
        if (Files.exists(hostHostname)) {
            assertThat(read(session, "hostname")).isNotEqualTo(Files.readString(hostHostname));
        }
    }

    @Test
    void anUploadThatDoesNotFitLeavesTheOldFileAsItWas() throws Exception {
        UUID session = start();
        write(session, "notes.txt", "old");

        // The workspace here holds 16 MB.
        assertThatThrownBy(() -> sandbox.writeFile(
                        session, "notes.txt", new ByteArrayInputStream(new byte[20 * 1024 * 1024]), MAX_UPLOAD))
                .isInstanceOf(FileTooLargeException.class)
                .hasMessage("The file does not fit in the space left in /workspace");

        assertThat(read(session, "notes.txt")).isEqualTo("old");
        assertThat(sandbox.listFiles(session).files()).extracting(WorkspaceFile::path).containsExactly("notes.txt");
    }

    @Test
    void anUploadOverItsLimitIsRefusedBeforeItReachesTheWorkspace() throws Exception {
        UUID session = start();

        assertThatThrownBy(() -> sandbox.writeFile(session, "big.bin", new ByteArrayInputStream(new byte[2048]), 1024))
                .isInstanceOf(FileTooLargeException.class)
                .hasMessage("The file is larger than 1024 bytes, the most one upload may be");

        assertThat(sandbox.listFiles(session).files()).isEmpty();
    }

    @Test
    void aFolderCannotBeReplacedByAnUpload() throws Exception {
        UUID session = start();
        exec(session, "shell", "mkdir data");

        assertThatThrownBy(() -> write(session, "data", "x"))
                .isInstanceOf(InvalidWorkspacePathException.class)
                .hasMessageStartingWith("data cannot be written: ");

        assertThat(sandbox.listFiles(session).files())
                .extracting(WorkspaceFile::path, WorkspaceFile::type)
                .containsExactly(tuple("data", WorkspaceFile.Type.FOLDER));
    }

    @Test
    void aFileWithTheLongestNameAllowedCanBeUploaded() throws Exception {
        UUID session = start();
        String name = "n".repeat(255);

        write(session, "data/" + name, "hello");

        assertThat(read(session, "data/" + name)).isEqualTo("hello");
        assertThat(sandbox.listFiles(session).files())
                .extracting(WorkspaceFile::path)
                .containsExactly("data", "data/" + name);
    }

    @Test
    void theHostCopyOfAnUploadIsRemovedOnceItIsInTheWorkspace() throws Exception {
        UUID session = start();

        write(session, "notes.txt", "hello");

        try (Stream<Path> files = Files.list(JOBS_DIR.resolve("sessions").resolve(WORKER).resolve(session.toString()))) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    void theFilesOfASessionThatIsNotRunningHereCannotBeReached() {
        UUID elsewhere = UUID.randomUUID();

        assertThatThrownBy(() -> sandbox.listFiles(elsewhere)).isExactlyInstanceOf(SandboxException.class);
        assertThatThrownBy(() -> read(elsewhere, "notes.txt")).isExactlyInstanceOf(SandboxException.class);
        assertThatThrownBy(() -> write(elsewhere, "notes.txt", "x")).isExactlyInstanceOf(SandboxException.class);
    }

    // ---- helpers ----------------------------------------------------------------------------

    private static void write(UUID session, String path, String text) throws SandboxException {
        sandbox.writeFile(session, path, new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)), MAX_UPLOAD);
    }

    private static String read(UUID session, String path) throws SandboxException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        sandbox.readFile(session, path, out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private static String sha256(byte[] content) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private UUID start() throws SandboxException {
        return start(128);
    }

    private static SessionSpec spec(UUID session, String workerId, String environment, int lifetimeSec) {
        return new SessionSpec(session, workerId, environment, 500, 128, WORKSPACE_MB, PROCESSES, lifetimeSec);
    }

    private UUID start(int memoryMb) throws SandboxException {
        return start(memoryMb, WORKSPACE_MB, PROCESSES);
    }

    private UUID start(int memoryMb, int workspaceMb, int processes) throws SandboxException {
        UUID session = UUID.randomUUID();
        started.add(session);
        sandbox.start(new SessionSpec(session, WORKER, "python", 500, memoryMb, workspaceMb, processes, 120));
        return session;
    }

    private static SandboxResult exec(UUID session, String kind, String code) throws SandboxException {
        return sandbox.exec(session, new ExecSpec(UUID.randomUUID(), kind, code, null, 10));
    }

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
