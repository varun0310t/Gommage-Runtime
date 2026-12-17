package io.gommage.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Network;
import io.gommage.common.session.InvalidWorkspacePathException;
import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import io.gommage.sandbox.SandboxProperties.Environment;
import io.gommage.sandbox.SandboxProperties.ExecKind;
import io.gommage.sandbox.SandboxResult.Outcome;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * Needs Docker, and the sandbox-python and gommage-egress-proxy images, which the Gradle test task
 * builds first. Session network access is on, and needs a Docker that supports the isolated
 * gateway mode. Creates the shared gommage-egress network if it is missing, as a worker would.
 */
@ExtendWith(OutputCaptureExtension.class)
class DockerSessionSandboxTests {

    private static final String WORKER = "session-test-worker";

    private static final int WORKSPACE_MB = 16;
    private static final int PROCESSES = 64;

    /** More than the workspace has room for. */
    private static final long MAX_UPLOAD = 64L * 1024 * 1024;

    /** Inside the project folder: Docker Desktop only mounts folders under the home directory. */
    private static final Path JOBS_DIR = Path.of("build", "test-session-jobs").toAbsolutePath();

    private static final String POOL = "10.250.0.0/16";
    private static final String EGRESS_NETWORK = "gommage-egress";

    private static final SandboxProperties PROPERTIES = properties(new SandboxProperties.Egress(
            true, false, POOL, 28, EGRESS_NETWORK, "gommage-egress-proxy", 3128, 64, List.of(), 32));

    private static DockerClient docker;
    private static SessionNetworks networks;
    private static DockerSessionSandbox sandbox;

    private final List<UUID> started = new ArrayList<>();

    @BeforeAll
    static void connect() {
        docker = new SandboxConfiguration().dockerClient(PROPERTIES);
        networks = new SessionNetworks(docker, PROPERTIES.egress());
        networks.ensureEgressNetwork();
        sandbox = sandbox(PROPERTIES);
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
        assertThat(docker.listNetworksCmd()
                        .withFilter("label", List.of(DockerSessionSandbox.SESSION_ID_LABEL))
                        .exec())
                .as("session networks still present")
                .isEmpty();
        assertThat(sessionFolders()).as("session folders still present").isEmpty();
        assertThat(proxyFolders()).as("proxy folders still present").isEmpty();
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

        String containerId = sandbox.start(new SessionSpec(session, WORKER, "python", NetworkLevel.OFF, List.of(), 750, 96, 24, 32, 120));

        HostConfig host = docker.inspectContainerCmd(containerId).exec().getHostConfig();
        assertThat(host.getMemory()).isEqualTo(120L * 1024 * 1024);
        assertThat(host.getMemorySwap()).isEqualTo(120L * 1024 * 1024);
        assertThat(host.getNanoCPUs()).isEqualTo(750_000_000L);
        assertThat(host.getPidsLimit()).isEqualTo(32L);
        assertThat(host.getNetworkMode()).isEqualTo("none");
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
        DockerSessionSandbox restarted = sandbox(PROPERTIES);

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

    // ---- network access ---------------------------------------------------------------------

    @Test
    void aNetworkedSessionRunsOnASealedNetworkOfItsOwn() throws Exception {
        UUID session = UUID.randomUUID();
        started.add(session);

        String containerId = sandbox.start(networkedSpec(session, WORKER));

        String name = "gommage-net-" + session;
        assertThat(docker.inspectContainerCmd(containerId).exec().getNetworkSettings().getNetworks())
                .containsOnlyKeys(name);
        Network network = docker.inspectNetworkCmd().withNetworkId(name).exec();
        assertThat(network.getInternal()).isTrue();
        assertThat(network.getOptions()).containsEntry("com.docker.network.bridge.gateway_mode_ipv4", "isolated");
        assertThat(network.getIpam().getConfig()).singleElement().satisfies(config -> {
            Ipv4Subnet subnet = Ipv4Subnet.parseOrNull(config.getSubnet());
            assertThat(subnet.prefix()).isEqualTo(28);
            assertThat(subnet.overlaps(Ipv4Subnet.parseOrNull(POOL))).isTrue();
            assertThat(config.getGateway()).isNullOrEmpty();
        });
        assertThat(network.getLabels()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "gommage.network", "session",
                DockerSessionSandbox.SESSION_ID_LABEL, session.toString(),
                WorkerIds.LABEL, WORKER));
    }

    @Test
    void aNetworkedSessionCannotReachTheHostTheInternetOrAnotherSession() throws Exception {
        UUID other = startNetworked(WORKER);
        // A server in the other session, so a refusal there could only come from the network.
        exec(other, "shell", "python -m http.server 8000 >/dev/null 2>&1 &");
        assertThat(exec(other, "python", tcpProbe("127.0.0.1", 8000)).stdout()).isEqualTo("open\n");
        String otherIp = ipOf(other);
        UUID session = startNetworked(WORKER);

        SandboxResult result = exec(session, "python", """
                import socket
                routes = [line.split()[1] for line in open('/proc/net/route').read().splitlines()[1:]]
                print('default route' if '00000000' in routes else 'no default route')
                for name in ['host.docker.internal', 'pypi.org']:
                    try:
                        socket.getaddrinfo(name, 443)
                        print(name, 'resolves')
                    except OSError:
                        print(name, 'does not resolve')
                for host, port in [('192.168.65.254', 80), ('1.1.1.1', 443), ('%s', 8000)]:
                    try:
                        socket.create_connection((host, port), timeout=2).close()
                        print(host, 'open')
                    except OSError:
                        print(host, 'closed')
                """.formatted(otherIp));

        assertThat(result.stdout()).isEqualTo(String.join("\n",
                "no default route",
                "host.docker.internal does not resolve",
                "pypi.org does not resolve",
                "192.168.65.254 closed",
                "1.1.1.1 closed",
                otherIp + " closed",
                ""));
    }

    @Test
    void twoNetworkedSessionsGetSubnetsOfTheirOwn() throws Exception {
        UUID first = startNetworked(WORKER);
        UUID second = startNetworked(WORKER);

        assertThat(subnetOf(first)).isNotEqualTo(subnetOf(second));
    }

    @Test
    void aSubnetThatIsTakenIsSkipped() throws Exception {
        UUID before = startNetworked(WORKER);
        String freed = subnetOf(before);
        sandbox.destroy(before);
        // Someone else's network now has the subnet the next session would have had.
        String squatter = docker.createNetworkCmd()
                .withName("gommage-test-squatter-" + UUID.randomUUID())
                .withInternal(true)
                .withIpam(new Network.Ipam().withConfig(new Network.Ipam.Config().withSubnet(freed)))
                .exec()
                .getId();
        try {
            UUID session = startNetworked(WORKER);

            assertThat(subnetOf(session)).isNotEqualTo(freed);
        } finally {
            docker.removeNetworkCmd(squatter).exec();
        }
    }

    @Test
    void destroyRemovesTheNetworkAfterTheContainer() throws Exception {
        UUID session = startNetworked(WORKER);

        sandbox.destroy(session);

        assertThat(containersOf(session)).isZero();
        assertThat(networksOf(session)).isZero();
    }

    @Test
    void aNetworkedSessionThatCannotStartLeavesNoNetwork() throws Exception {
        UUID session = UUID.randomUUID();
        started.add(session);

        assertThatThrownBy(() -> sandbox.start(networkedSpec(session, WORKER, "missing-image")))
                .isInstanceOf(SandboxException.class)
                .hasMessageContaining("gommage-no-such-image");
        // The proxy had started.
        assertThat(containersOf(session)).isZero();
        assertThat(networksOf(session)).isZero();
        assertThat(proxyFolders()).isEmpty();
    }

    @Test
    void aNetworkedSessionIsRefusedWhileEgressIsOff() {
        UUID session = UUID.randomUUID();
        started.add(session);
        DockerSessionSandbox egressOff = sandbox(properties(null));

        assertThatThrownBy(() -> egressOff.start(networkedSpec(session, WORKER)))
                .isInstanceOf(SandboxException.class)
                .hasMessageContaining("gommage.sandbox.egress.enabled is off");
        assertThat(containersOf(session)).isZero();
        assertThat(networksOf(session)).isZero();
    }

    @Test
    void removeLeftoversRemovesOnlyThatWorkersNetworks() throws Exception {
        UUID mine = startNetworked(WORKER);
        UUID someoneElses = startNetworked("another-worker");

        assertThat(sandbox.removeLeftovers(WORKER)).containsExactly(mine);

        assertThat(containersOf(mine)).isZero();
        assertThat(networksOf(mine)).isZero();
        // Its sandbox and its proxy.
        assertThat(containersOf(someoneElses)).isEqualTo(2);
        assertThat(networksOf(someoneElses)).isEqualTo(1);
        assertThat(proxyFolders()).containsExactly(someoneElses.toString());
    }

    @Test
    void removeLeftoversAlsoRemovesTheProxyAndNetworkOfASessionWhoseSandboxIsGone() throws Exception {
        UUID session = UUID.randomUUID();
        started.add(session);
        String containerId = sandbox.start(networkedSpec(session, WORKER));
        // As a sandbox that removed itself at the end of its lifetime, while its worker was down.
        docker.removeContainerCmd(containerId).withForce(true).exec();

        assertThat(sandbox(PROPERTIES).removeLeftovers(WORKER)).containsExactly(session);
        assertThat(containersOf(session)).isZero();
        assertThat(networksOf(session)).isZero();
        assertThat(proxyFolders()).isEmpty();
    }

    @Test
    void theProxyStopsAtTheEndOfTheSessionsLifetimeToo() throws Exception {
        UUID session = UUID.randomUUID();
        started.add(session);
        sandbox.start(new SessionSpec(
                session, WORKER, "python", NetworkLevel.ALLOWLIST, List.of("pypi.org"), 500, 128, WORKSPACE_MB, PROCESSES, 3));

        await().atMost(Duration.ofSeconds(20))
                .until(() -> !Boolean.TRUE.equals(proxyOf(session).getState().getRunning()));
        assertThat(sandbox.isRunning(session)).isFalse();
    }

    @Test
    void thisDockerCanSealANetworkAndTheCheckLeavesNothing() {
        networks.checkIsolatedMode();

        assertThat(docker.listNetworksCmd().withFilter("label", List.of("gommage.network=check")).exec())
                .isEmpty();
    }

    @Test
    void anAllowlistProxyRefusesEveryUnlistedHostAndEveryInsideAddress() throws Exception {
        UUID other = startNetworked(WORKER);
        UUID session = startNetworked(WORKER, NetworkLevel.ALLOWLIST, List.of("example.com"));

        Map<String, String> answers = probe(session, insideTargets(session, other));

        assertThat(answers).hasSize(insideTargets(session, other).size()).allSatisfy((request, status) ->
                assertThat(status).as(request).isEqualTo("403"));
    }

    @Test
    void aPublicProxyRefusesEveryInsideAddressAndOtherPorts() throws Exception {
        UUID other = startNetworked(WORKER);
        UUID session = startNetworked(WORKER, NetworkLevel.PUBLIC, List.of());

        Map<String, String> answers = probe(session, insideTargets(session, other));

        assertThat(answers).hasSize(insideTargets(session, other).size()).allSatisfy((request, status) -> {
            if (request.contains("docker.internal")) {
                // Refused as an address where the name resolves, as it does on Docker Desktop.
                // Where it does not, as on a Linux server, the proxy has nowhere to go: 503.
                assertThat(status).as(request).isIn("403", "503");
            } else {
                assertThat(status).as(request).isEqualTo("403");
            }
        });
    }

    @Test
    void theSandboxReachesItsProxyButNotTheProxysWayOut() throws Exception {
        UUID session = startNetworked(WORKER);
        String egressIp = proxyOf(session).getNetworkSettings().getNetworks().get(EGRESS_NETWORK).getIpAddress();

        assertThat(exec(session, "python", tcpProbe(proxyIpOf(session), 3128)).stdout()).isEqualTo("open\n");
        assertThat(exec(session, "python", tcpProbe(egressIp, 3128)).stdout()).isEqualTo("closed\n");
    }

    @Test
    void theSandboxsProgramsFindTheProxyInTheirEnvironment() throws Exception {
        UUID session = startNetworked(WORKER);
        String url = "http://" + proxyIpOf(session) + ":3128";

        SandboxResult result = exec(session, "shell", "env | grep -i -e proxy -e NODE_USE | sort");

        assertThat(result.stdout().lines()).containsExactly(
                "HTTPS_PROXY=" + url,
                "HTTP_PROXY=" + url,
                "NODE_USE_ENV_PROXY=1",
                "NO_PROXY=localhost,127.0.0.1",
                "http_proxy=" + url,
                "https_proxy=" + url,
                "no_proxy=localhost,127.0.0.1");
    }

    @Test
    void theProxyIsLockedDownAsTightlyAsASandbox() throws Exception {
        UUID session = startNetworked(WORKER);

        InspectContainerResponse proxy = proxyOf(session);

        HostConfig host = proxy.getHostConfig();
        assertThat(host.getReadonlyRootfs()).isTrue();
        assertThat(host.getCapDrop()).containsExactly(Capability.ALL);
        assertThat(host.getSecurityOpts()).containsExactly("no-new-privileges");
        assertThat(host.getMemory()).isEqualTo(64L * 1024 * 1024);
        assertThat(host.getMemorySwap()).isEqualTo(64L * 1024 * 1024);
        assertThat(host.getAutoRemove()).isFalse();
        assertThat(proxy.getNetworkSettings().getNetworks()).containsOnlyKeys("gommage-net-" + session, EGRESS_NETWORK);
        assertThat(proxy.getConfig().getLabels()).containsEntry(SessionProxies.ROLE_LABEL, "proxy");
        // Squid runs as its own user, never as root.
        assertThat(execIn(proxy.getId(), "sh", "-c", "grep ^Uid: /proc/1/status; id -u squid"))
                .matches("Uid:\\t(\\d+)\\t\\1\\t\\1\\t\\1\\n\\1\\n")
                .doesNotStartWith("Uid:\t0\t");
    }

    @Test
    void destroyLeavesNoProxyNetworkOrProxyFolder() throws Exception {
        UUID session = startNetworked(WORKER);
        assertThat(proxyFolders()).containsExactly(session.toString());

        sandbox.destroy(session);

        assertThat(containersOf(session)).isZero();
        assertThat(networksOf(session)).isZero();
        assertThat(proxyFolders()).isEmpty();
    }

    @Test
    void aSessionWhoseProxyStoppedIsNoLongerRunning() throws Exception {
        UUID session = startNetworked(WORKER);
        assertThat(sandbox.isRunning(session)).isTrue();

        docker.killContainerCmd(proxyOf(session).getId()).exec();

        assertThat(sandbox.isRunning(session)).isFalse();
    }

    @Test
    void aProxyThatCannotStartFailsTheStartAndLeavesNothing() throws Exception {
        UUID session = UUID.randomUUID();
        started.add(session);
        DockerSessionSandbox noProxyImage = sandbox(properties(new SandboxProperties.Egress(
                true, false, POOL, 28, EGRESS_NETWORK, "gommage-no-such-image", 3128, 64, List.of(), 32)));

        assertThatThrownBy(() -> noProxyImage.start(networkedSpec(session, WORKER)))
                .isInstanceOf(SandboxException.class)
                .hasMessageContaining("gommage-no-such-image");
        assertThat(containersOf(session)).isZero();
        assertThat(networksOf(session)).isZero();
        assertThat(proxyFolders()).isEmpty();
    }

    @Test
    void aMissingProxyImageIsFoundBeforeAnySessionNeedsIt() {
        SessionProxies proxies = new SessionProxies(docker, properties(new SandboxProperties.Egress(
                true, false, POOL, 28, EGRESS_NETWORK, "gommage-no-such-image", 3128, 64, List.of(), 32)));

        assertThatThrownBy(proxies::checkImage)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("./gradlew sandboxImages");
        new SessionProxies(docker, PROPERTIES).checkImage();
    }

    @Test
    void theEgressNetworkIsCreatedWithIccOffAndAWrongOneIsRefused() {
        String fresh = "gommage-test-egress-" + UUID.randomUUID();
        String wrong = "gommage-test-egress-" + UUID.randomUUID();
        docker.createNetworkCmd().withName(wrong).withInternal(true).exec();
        try {
            egressNetworks(fresh).ensureEgressNetwork();
            Network created = docker.inspectNetworkCmd().withNetworkId(fresh).exec();
            assertThat(created.getInternal()).isFalse();
            assertThat(created.getOptions()).containsEntry("com.docker.network.bridge.enable_icc", "false");
            assertThat(created.getLabels()).containsEntry("gommage.network", "egress");
            // A second worker finds it as it is.
            egressNetworks(fresh).ensureEgressNetwork();

            assertThatThrownBy(() -> egressNetworks(wrong).ensureEgressNetwork())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(wrong);
        } finally {
            docker.removeNetworkCmd(wrong).exec();
            try {
                docker.removeNetworkCmd(fresh).exec();
            } catch (NotFoundException e) {
                // Never created.
            }
        }
    }

    @Test
    void aSessionCannotOpenMoreConnectionsThroughItsProxyThanItsLimit() throws Exception {
        UUID session = UUID.randomUUID();
        started.add(session);
        DockerSessionSandbox twoConnections = sandbox(properties(new SandboxProperties.Egress(
                true, false, POOL, 28, EGRESS_NETWORK, "gommage-egress-proxy", 3128, 64, List.of(), 2)));
        twoConnections.start(networkedSpec(session, WORKER));

        SandboxResult result = twoConnections.exec(session, new ExecSpec(UUID.randomUUID(), "python", """
                import os, socket, time
                from urllib.parse import urlsplit
                proxy = urlsplit(os.environ['HTTPS_PROXY'])
                def ask():
                    with socket.create_connection((proxy.hostname, proxy.port), timeout=5) as connection:
                        connection.sendall(b'CONNECT example.com:443 HTTP/1.1\\r\\nHost: example.com:443\\r\\n\\r\\n')
                        try:
                            return 'answered' if connection.recv(100) else 'closed'
                        except OSError:
                            return 'closed'
                held = [socket.create_connection((proxy.hostname, proxy.port), timeout=5) for _ in range(2)]
                time.sleep(0.5)
                print(ask())
                for connection in held:
                    connection.close()
                time.sleep(0.5)
                print(ask())
                """, null, 30));

        assertThat(result.stdout()).as(result.stderr()).isEqualTo("closed\nanswered\n");
    }

    @Test
    void endingASessionCopiesWhereItWentIntoTheWorkersLog(CapturedOutput output) throws Exception {
        UUID session = startNetworked(WORKER);
        probe(session, List.of("CONNECT example.com:443"));

        sandbox.destroy(session);

        // ABORTED: the probe hangs up as soon as it has the status.
        assertThat(output.getOut()).containsPattern(
                "Session " + session + " egress: [0-9.]+ [0-9.]+ TCP_DENIED(_ABORTED)?/403 CONNECT example.com:443 -");
    }

    @Test
    void aRestartedWorkerCopiesWhereItsLeftoverSessionsWentIntoItsLog(CapturedOutput output) throws Exception {
        UUID session = startNetworked(WORKER);
        probe(session, List.of("CONNECT example.com:443"));

        sandbox(PROPERTIES).removeLeftovers(WORKER);

        assertThat(output.getOut()).contains("Session " + session + " egress: ").contains("CONNECT example.com:443");
    }

    // ---- through the proxy to the internet, when this machine has it --------------------------

    @Test
    void anAllowlistSessionReachesItsHostThroughTheProxy() throws Exception {
        assumeInternet();
        UUID session = startNetworked(WORKER, NetworkLevel.ALLOWLIST, List.of("pypi.org"));

        assertThat(probe(session, List.of("CONNECT pypi.org:443"))).containsEntry("CONNECT pypi.org:443", "200");
        // Through HTTPS_PROXY, as any program would go.
        SandboxResult fetch = exec(session, "python", """
                import urllib.request
                print(urllib.request.urlopen('https://pypi.org/simple/', timeout=20).status)
                """);
        assertThat(fetch.stdout()).as(fetch.stderr()).isEqualTo("200\n");
    }

    @Test
    void aPublicSessionReachesAnyHostThroughTheProxy() throws Exception {
        assumeInternet();
        UUID session = startNetworked(WORKER, NetworkLevel.PUBLIC, List.of());

        assertThat(probe(session, List.of("CONNECT example.com:443"))).containsEntry("CONNECT example.com:443", "200");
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

    private static SandboxProperties properties(SandboxProperties.Egress egress) {
        Map<String, ExecKind> kinds = Map.of(
                "python", new ExecKind("py", List.of("python")),
                "shell", new ExecKind("sh", List.of("sh")));
        return new SandboxProperties(
                JOBS_DIR,
                null,
                Map.of(),
                1024 * 1024,
                64,
                64,
                256,
                new SandboxProperties.Sessions(Map.of(
                        "python", new Environment("sandbox-python", kinds),
                        "missing-image", new Environment("gommage-no-such-image", kinds))),
                egress);
    }

    private static DockerSessionSandbox sandbox(SandboxProperties properties) {
        return new DockerSessionSandbox(
                docker, properties, new SessionNetworks(docker, properties.egress()), new SessionProxies(docker, properties));
    }

    private static SessionSpec networkedSpec(UUID session, String workerId) {
        return networkedSpec(session, workerId, "python");
    }

    private static SessionSpec networkedSpec(UUID session, String workerId, String environment) {
        return networkedSpec(session, workerId, environment, NetworkLevel.ALLOWLIST, List.of("pypi.org"));
    }

    private static SessionSpec networkedSpec(
            UUID session, String workerId, String environment, NetworkLevel network, List<String> hosts) {
        return new SessionSpec(
                session,
                workerId,
                environment,
                network,
                hosts,
                500,
                128,
                WORKSPACE_MB,
                PROCESSES,
                120);
    }

    private UUID startNetworked(String workerId) throws SandboxException {
        return startNetworked(workerId, NetworkLevel.ALLOWLIST, List.of("pypi.org"));
    }

    private UUID startNetworked(String workerId, NetworkLevel network, List<String> hosts) throws SandboxException {
        UUID session = UUID.randomUUID();
        started.add(session);
        sandbox.start(networkedSpec(session, workerId, "python", network, hosts));
        return session;
    }

    /** Tries for up to 5 seconds, for a server that is still starting. */
    private static String tcpProbe(String host, int port) {
        return """
                import socket, time
                for _ in range(50):
                    try:
                        socket.create_connection(('%s', %d), timeout=1).close()
                        print('open')
                        break
                    except OSError:
                        time.sleep(0.1)
                else:
                    print('closed')
                """.formatted(host, port);
    }

    private static String subnetOf(UUID session) {
        return docker.inspectNetworkCmd()
                .withNetworkId("gommage-net-" + session)
                .exec()
                .getIpam()
                .getConfig()
                .getFirst()
                .getSubnet();
    }

    /** Of the session's sandbox, not its proxy. */
    private static String ipOf(UUID session) {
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

    /** Each must be refused, whatever the session's level. */
    private static List<String> insideTargets(UUID session, UUID other) {
        return List.of(
                "CONNECT host.docker.internal:443",
                "CONNECT 192.168.65.254:443",
                "CONNECT 172.17.0.1:443",
                "CONNECT 10.0.0.1:443",
                "CONNECT 127.0.0.1:443",
                "CONNECT [::1]:443",
                "GET http://169.254.169.254/",
                "CONNECT " + proxyIpOf(session) + ":3128",
                "CONNECT " + ipOf(other) + ":443",
                "CONNECT example.com:25",
                "CONNECT example.com:80");
    }

    /** Runs egress-probe.py in the session: the status code the proxy answers each request with. */
    private static Map<String, String> probe(UUID session, List<String> requests) throws Exception {
        String script;
        try (InputStream in = DockerSessionSandboxTests.class.getResourceAsStream("/egress-probe.py")) {
            script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        SandboxResult result = sandbox.exec(
                session, new ExecSpec(UUID.randomUUID(), "python", script, String.join("\n", requests) + "\n", 60));
        assertThat(result.exitCode()).as(result.stderr()).isZero();
        Map<String, String> answers = new LinkedHashMap<>();
        result.stdout().lines().forEach(line -> {
            int last = line.lastIndexOf(' ');
            answers.put(line.substring(0, last), line.substring(last + 1));
        });
        return answers;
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

    private static InspectContainerResponse proxyOf(UUID session) {
        return docker.inspectContainerCmd("gommage-proxy-" + session).exec();
    }

    /** The subnet's second address. */
    private static String proxyIpOf(UUID session) {
        return Ipv4Subnet.parseOrNull(subnetOf(session)).address(2);
    }

    private static String execIn(String containerId, String... command) throws InterruptedException {
        String execId = docker.execCreateCmd(containerId)
                .withCmd(command)
                .withAttachStdout(true)
                .withAttachStderr(true)
                .exec()
                .getId();
        StringBuffer output = new StringBuffer();
        docker.execStartCmd(execId)
                .exec(new ResultCallback.Adapter<Frame>() {
                    @Override
                    public void onNext(Frame frame) {
                        output.append(new String(frame.getPayload(), StandardCharsets.UTF_8));
                    }
                })
                .awaitCompletion(10, TimeUnit.SECONDS);
        return output.toString();
    }

    private static SessionNetworks egressNetworks(String name) {
        return new SessionNetworks(docker, new SandboxProperties.Egress(
                true, false, POOL, 28, name, "gommage-egress-proxy", 3128, 64, List.of(), 32));
    }

    private static List<String> proxyFolders() throws IOException {
        return uuidFolders(JOBS_DIR.resolve("proxies"));
    }

    private static int networksOf(UUID session) {
        return docker.listNetworksCmd()
                .withFilter("label", List.of(DockerSessionSandbox.SESSION_ID_LABEL + "=" + session))
                .exec()
                .size();
    }

    private static SessionSpec spec(UUID session, String workerId, String environment, int lifetimeSec) {
        return new SessionSpec(session, workerId, environment, NetworkLevel.OFF, List.of(), 500, 128, WORKSPACE_MB, PROCESSES, lifetimeSec);
    }

    private UUID start(int memoryMb) throws SandboxException {
        return start(memoryMb, WORKSPACE_MB, PROCESSES);
    }

    private UUID start(int memoryMb, int workspaceMb, int processes) throws SandboxException {
        UUID session = UUID.randomUUID();
        started.add(session);
        sandbox.start(new SessionSpec(session, WORKER, "python", NetworkLevel.OFF, List.of(), 500, memoryMb, workspaceMb, processes, 120));
        return session;
    }

    private static SandboxResult exec(UUID session, String kind, String code) throws SandboxException {
        return sandbox.exec(session, new ExecSpec(UUID.randomUUID(), kind, code, null, 10));
    }

    private static List<String> sessionFolders() throws IOException {
        return uuidFolders(JOBS_DIR.resolve("sessions"));
    }

    private static List<String> uuidFolders(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return List.of();
        }
        try (Stream<Path> paths = Files.walk(dir)) {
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
