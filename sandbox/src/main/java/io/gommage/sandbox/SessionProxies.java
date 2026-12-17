package io.gommage.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.LogContainerCmd;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Volume;
import io.gommage.common.session.NetworkLevel;
import io.gommage.sandbox.SessionNetworks.SessionNetwork;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Each networked session's own Squid proxy: on the session network at the subnet's second address,
 * and on the shared egress network, which is its way out. Its squid.conf is in a host folder that
 * is never mounted into the sandbox.
 */
public final class SessionProxies {

    /** "proxy" on a session's proxy container. */
    public static final String ROLE_LABEL = "gommage.role";

    static final String PROXY_ROLE = "proxy";

    private static final String CONF_DIR = "/etc/gommage";

    private static final int CPU_MILLICORES = 250;
    private static final int PROCESSES = 64;
    private static final int TMPFS_MB = 8;

    /** What Squid logs once it listens. */
    private static final String READY_LINE = "Accepting HTTP Socket connections";
    private static final long READY_TIMEOUT_MILLIS = 10_000;
    private static final long POLL_MILLIS = 100;
    private static final int LOG_LINES_IN_ERRORS = 20;

    /** Squid's access log is its stdout. Docker keeps at most 8 MB of it. */
    private static final int TRAIL_LINES = 2000;

    private static final Logger log = LoggerFactory.getLogger(SessionProxies.class);

    /** Where each session went, so a report about this host's IP can be traced to a session. */
    private static final Logger trail = LoggerFactory.getLogger("io.gommage.sandbox.egress");

    private final DockerClient docker;
    private final SandboxProperties properties;
    private final SandboxProperties.Egress egress;

    public SessionProxies(DockerClient docker, SandboxProperties properties) {
        this.docker = docker;
        this.properties = properties;
        this.egress = properties.egress();
    }

    /**
     * Returns once the proxy listens. The caller removes what is left if this throws: the
     * container carries the session's label.
     *
     * @param lifetimeSec then Squid stops, as the sandbox does, even when its worker is gone
     * @return the proxy container's id
     */
    String start(
            UUID sessionId,
            String workerId,
            NetworkLevel level,
            List<String> hosts,
            SessionNetwork network,
            int lifetimeSec)
            throws SandboxException {
        Path dir = workerDir(workerId).resolve(sessionId.toString());
        try {
            HostFiles.createReadableDir(dir);
            HostFiles.writeReadableFile(
                    dir.resolve("squid.conf"),
                    SquidConfig.render(
                            level, hosts, network.proxyIp(), egress.proxyPort(), egress.deny(), egress.maxConnections()));
        } catch (IOException e) {
            throw new SandboxException("Could not write the proxy config of session " + sessionId + ": " + e.getMessage(), e);
        }
        HostConfig hostConfig = ContainerRestrictions.hostConfig(
                        properties, CPU_MILLICORES, egress.proxyMemoryMb(), PROCESSES, network.name())
                .withTmpFs(Map.of("/tmp", "rw,size=" + TMPFS_MB + "m"))
                .withBinds(new Bind(dir.toString(), new Volume(CONF_DIR), AccessMode.ro));
        String containerId;
        try {
            containerId = docker.createContainerCmd(egress.proxyImage())
                    .withName("gommage-proxy-" + sessionId)
                    .withCmd("timeout", Integer.toString(lifetimeSec), "squid", "-N", "-f", CONF_DIR + "/squid.conf")
                    // Pinned, so the sandbox's proxy variables can name it before it exists.
                    .withIpv4Address(network.proxyIp())
                    .withLabels(Map.of(
                            DockerSessionSandbox.SESSION_ID_LABEL, sessionId.toString(),
                            WorkerIds.LABEL, workerId,
                            ROLE_LABEL, PROXY_ROLE))
                    .withHostConfig(hostConfig)
                    .exec()
                    .getId();
            // Before the start, so Squid finds both addresses when it opens its port.
            docker.connectToNetworkCmd().withNetworkId(egress.network()).withContainerId(containerId).exec();
            docker.startContainerCmd(containerId).exec();
        } catch (NotFoundException e) {
            throw new SandboxException("Docker could not find what the proxy of session " + sessionId
                    + " needs. Is the image '" + egress.proxyImage() + "' built, and does the network '"
                    + egress.network() + "' exist? " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new SandboxException("Could not start the proxy of session " + sessionId + ": " + e.getMessage(), e);
        }
        awaitReady(sessionId, containerId);
        return containerId;
    }

    /** What the sandbox's programs need to find the proxy. Every docker exec inherits them. */
    List<String> sandboxEnv(SessionNetwork network) {
        String url = "http://" + network.proxyIp() + ":" + egress.proxyPort();
        return List.of(
                // curl reads only the lower-case http_proxy, other tools only the upper-case one.
                "HTTP_PROXY=" + url,
                "http_proxy=" + url,
                "HTTPS_PROXY=" + url,
                "https_proxy=" + url,
                "NO_PROXY=localhost,127.0.0.1",
                "no_proxy=localhost,127.0.0.1",
                // Without it, Node's fetch ignores the variables above.
                "NODE_USE_ENV_PROXY=1");
    }

    /**
     * Copies the end of the proxy's access log into this worker's log, one line per request, such as
     * "1734270000.123 10.250.0.1 TCP_DENIED/403 CONNECT example.com:443 -". Called before the proxy
     * is removed. Failing is only a warning: the session is ended all the same.
     */
    void logTrail(UUID sessionId, String containerId) {
        try {
            logOf(containerId, false, TRAIL_LINES)
                    .lines()
                    .forEach(line -> trail.info("Session {} egress: {}", sessionId, line));
        } catch (RuntimeException e) {
            log.warn("Could not read the access log of the proxy of session {}", sessionId, e);
        }
    }

    /** Session ids are unique, so the folder can be found without knowing the worker. */
    void removeFolder(UUID sessionId) {
        Path proxiesDir = properties.jobsDir().resolve("proxies");
        if (!Files.isDirectory(proxiesDir)) {
            return;
        }
        try (Stream<Path> workerDirs = Files.list(proxiesDir)) {
            workerDirs.forEach(workerDir -> HostFiles.deleteTree(workerDir.resolve(sessionId.toString())));
        } catch (IOException | UncheckedIOException e) {
            log.warn("Could not look for the proxy folder of session {}", sessionId, e);
        }
    }

    void removeLeftoverFolders(String workerId) {
        HostFiles.deleteTree(workerDir(workerId));
    }

    /** @throws IllegalStateException if the proxy image is not on this Docker */
    public void checkImage() {
        try {
            docker.inspectImageCmd(egress.proxyImage()).exec();
        } catch (NotFoundException e) {
            throw new IllegalStateException("The proxy image '" + egress.proxyImage()
                    + "' (gommage.sandbox.egress.proxy-image) is not on this Docker. Build it with ./gradlew sandboxImages,"
                    + " or turn gommage.sandbox.egress.enabled off.", e);
        }
    }

    private void awaitReady(UUID sessionId, String containerId) throws SandboxException {
        long deadline = System.currentTimeMillis() + READY_TIMEOUT_MILLIS;
        while (true) {
            String output = logOf(containerId, true, null);
            if (output.contains(READY_LINE)) {
                return;
            }
            boolean running = Boolean.TRUE.equals(
                    docker.inspectContainerCmd(containerId).exec().getState().getRunning());
            if (!running || System.currentTimeMillis() > deadline) {
                throw new SandboxException("The proxy of session " + sessionId
                        + (running ? " did not start listening within " + READY_TIMEOUT_MILLIS / 1000 + " s" : " stopped")
                        + ". The end of its log:\n" + lastLines(output));
            }
            try {
                Thread.sleep(POLL_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new SandboxException("Interrupted while the proxy of session " + sessionId + " started", e);
            }
        }
    }

    /** @param tail the last lines only, or null for all of it */
    private String logOf(String containerId, boolean withStderr, Integer tail) {
        // Written by docker-java's thread.
        StringBuffer output = new StringBuffer();
        LogContainerCmd command = docker.logContainerCmd(containerId).withStdOut(true).withStdErr(withStderr);
        command = tail == null ? command.withTailAll() : command.withTail(tail);
        try {
            command.exec(new ResultCallback.Adapter<Frame>() {
                        @Override
                        public void onNext(Frame frame) {
                            if (frame.getPayload() != null) {
                                output.append(new String(frame.getPayload(), StandardCharsets.UTF_8));
                            }
                        }
                    })
                    .awaitCompletion(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return output.toString();
    }

    private static String lastLines(String output) {
        List<String> lines = output.lines().toList();
        return String.join("\n", lines.subList(Math.max(0, lines.size() - LOG_LINES_IN_ERRORS), lines.size()));
    }

    private Path workerDir(String workerId) {
        return properties.jobsDir().resolve("proxies").resolve(WorkerIds.checked(workerId));
    }
}
