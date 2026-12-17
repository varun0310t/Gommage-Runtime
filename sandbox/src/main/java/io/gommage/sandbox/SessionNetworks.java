package io.gommage.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.exception.DockerException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Network;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * A networked session's own Docker network: internal, so it has no route out, and with an isolated
 * gateway, so not even the Docker host has an address on it. Measured on Docker Desktop, a sandbox
 * on such a network reaches only the other containers on it. A plain internal network still leaves
 * the gateway reachable, which on a Linux server is the host itself.
 */
public final class SessionNetworks {

    /** "session" on a session's network. */
    public static final String NETWORK_LABEL = "gommage.network";

    static final String SESSION_NETWORK = "session";

    /** "egress" on the network every worker's proxies share. */
    static final String EGRESS_NETWORK = "egress";

    static final String ISOLATED_GATEWAY_OPTION = "com.docker.network.bridge.gateway_mode_ipv4";

    static final String ICC_OPTION = "com.docker.network.bridge.enable_icc";

    /** How often a subnet may be taken by someone else between looking and creating. */
    private static final int MAX_RACES = 16;

    private static final int REMOVE_ATTEMPTS = 5;

    private static final long REMOVE_PAUSE_MILLIS = 200;

    private static final Logger log = LoggerFactory.getLogger(SessionNetworks.class);

    private final DockerClient docker;
    private final SandboxProperties.Egress egress;

    /**
     * @param name gommage-net-&lt;session id&gt;
     * @param proxyIp the subnet's second address, kept for the session's proxy
     */
    public record SessionNetwork(String name, String subnet, String proxyIp) {
    }

    public SessionNetworks(DockerClient docker, SandboxProperties.Egress egress) {
        this.docker = docker;
        this.egress = egress;
    }

    /**
     * Takes the first subnet of the pool that no Docker network overlaps. Synchronized, so this
     * worker's own sessions never race for one.
     */
    public synchronized SessionNetwork create(UUID sessionId, String workerId) throws SandboxException {
        Ipv4Subnet pool = egress.pool();
        List<Ipv4Subnet> taken = takenSubnets();
        int races = 0;
        for (long i = 0; i < pool.parts(egress.subnetPrefix()); i++) {
            Ipv4Subnet subnet = pool.part(i, egress.subnetPrefix());
            if (taken.stream().anyMatch(subnet::overlaps)) {
                continue;
            }
            String name = nameOf(sessionId);
            try {
                docker.createNetworkCmd()
                        .withName(name)
                        .withDriver("bridge")
                        .withInternal(true)
                        .withOptions(Map.of(ISOLATED_GATEWAY_OPTION, "isolated"))
                        .withIpam(new Network.Ipam().withConfig(new Network.Ipam.Config().withSubnet(subnet.toString())))
                        .withLabels(Map.of(
                                NETWORK_LABEL, SESSION_NETWORK,
                                DockerSessionSandbox.SESSION_ID_LABEL, sessionId.toString(),
                                WorkerIds.LABEL, workerId))
                        .exec();
                return new SessionNetwork(name, subnet.toString(), subnet.address(2));
            } catch (DockerException e) {
                // Another worker on this Docker took it since the list was read.
                if (!String.valueOf(e.getMessage()).contains("overlaps") || ++races > MAX_RACES) {
                    throw new SandboxException(
                            "Could not create the network of session " + sessionId + ": " + e.getMessage(), e);
                }
                taken.add(subnet);
            }
        }
        throw new SandboxException("No free /" + egress.subnetPrefix() + " is left in " + pool
                + " (gommage.sandbox.egress.subnet-pool) for the network of session " + sessionId);
    }

    /** Its containers must be gone first. A network already gone is fine. */
    public void remove(UUID sessionId) {
        removeAll(Map.of(DockerSessionSandbox.SESSION_ID_LABEL, sessionId.toString()));
    }

    /** For a worker starting up after a crash. */
    public void removeLeftovers(String workerId) {
        removeAll(Map.of(NETWORK_LABEL, SESSION_NETWORK, WorkerIds.LABEL, workerId));
    }

    /**
     * Creates and removes a throwaway sealed network.
     *
     * @throws IllegalStateException if Docker refuses the isolated gateway, or ignores it and gives
     *     the network a gateway anyway
     */
    public void checkIsolatedMode() {
        String name = "gommage-isolation-check-" + UUID.randomUUID();
        String id = null;
        try {
            id = docker.createNetworkCmd()
                    .withName(name)
                    .withDriver("bridge")
                    .withInternal(true)
                    .withOptions(Map.of(ISOLATED_GATEWAY_OPTION, "isolated"))
                    .withLabels(Map.of(NETWORK_LABEL, "check"))
                    .exec()
                    .getId();
            Network network = docker.inspectNetworkCmd().withNetworkId(id).exec();
            boolean hasGateway = network.getIpam() != null
                    && network.getIpam().getConfig() != null
                    && network.getIpam().getConfig().stream()
                            .map(Network.Ipam.Config::getGateway)
                            .anyMatch(gateway -> gateway != null && !gateway.isBlank());
            if (hasGateway) {
                throw new IllegalStateException(cannotSeal("it gave a sealed network a gateway anyway"));
            }
        } catch (DockerException e) {
            throw new IllegalStateException(cannotSeal(e.getMessage()), e);
        } finally {
            if (id != null) {
                removeNetwork(id);
            }
        }
    }

    /**
     * Creates the network the proxies reach the internet through, unless it exists. It is shared by
     * every worker on this Docker and never removed. With ICC off, one session's proxy cannot reach
     * another's.
     *
     * @throws IllegalStateException if a network of that name exists but is not such a network
     */
    public void ensureEgressNetwork() {
        String name = egress.network();
        Network network = inspectOrNull(name);
        if (network == null) {
            try {
                docker.createNetworkCmd()
                        .withName(name)
                        .withDriver("bridge")
                        .withOptions(Map.of(ICC_OPTION, "false"))
                        .withLabels(Map.of(NETWORK_LABEL, EGRESS_NETWORK))
                        .exec();
                log.info("Created the network {}, which session proxies reach the internet through", name);
            } catch (DockerException e) {
                // Another worker on this Docker made it first.
                if (!String.valueOf(e.getMessage()).contains("already exists")) {
                    throw new IllegalStateException("Could not create the network " + name + ": " + e.getMessage(), e);
                }
            }
            network = docker.inspectNetworkCmd().withNetworkId(name).exec();
        }
        boolean iccOff = network.getOptions() != null && "false".equals(network.getOptions().get(ICC_OPTION));
        if (!"bridge".equals(network.getDriver()) || Boolean.TRUE.equals(network.getInternal()) || !iccOff) {
            throw new IllegalStateException("The network " + name + " (gommage.sandbox.egress.network) exists, but is not"
                    + " a bridge with a way out and " + ICC_OPTION + "=false. Remove it, and the worker creates it"
                    + " as it should be.");
        }
    }

    private Network inspectOrNull(String name) {
        try {
            return docker.inspectNetworkCmd().withNetworkId(name).exec();
        } catch (NotFoundException e) {
            return null;
        }
    }

    static String nameOf(UUID sessionId) {
        return "gommage-net-" + sessionId;
    }

    private static String cannotSeal(String why) {
        return "This Docker cannot seal session networks (" + why + "), so sessions cannot get network "
                + "access here. It needs a Docker Engine that supports " + ISOLATED_GATEWAY_OPTION
                + "=isolated. Or turn gommage.sandbox.egress.enabled off.";
    }

    private List<Ipv4Subnet> takenSubnets() {
        List<Ipv4Subnet> taken = new ArrayList<>();
        for (Network network : docker.listNetworksCmd().exec()) {
            if (network.getIpam() == null || network.getIpam().getConfig() == null) {
                continue;
            }
            for (Network.Ipam.Config config : network.getIpam().getConfig()) {
                try {
                    Ipv4Subnet subnet = Ipv4Subnet.parseOrNull(config.getSubnet());
                    if (subnet != null) {
                        taken.add(subnet);
                    }
                } catch (IllegalArgumentException e) {
                    // Docker would not have made it. Not ours to judge.
                }
            }
        }
        return taken;
    }

    private void removeAll(Map<String, String> labels) {
        List<String> filter = labels.entrySet().stream().map(label -> label.getKey() + "=" + label.getValue()).toList();
        try {
            docker.listNetworksCmd().withFilter("label", filter).exec().stream()
                    .map(Network::getId)
                    .filter(Objects::nonNull)
                    .forEach(this::removeNetwork);
        } catch (RuntimeException e) {
            log.warn("Could not look for the networks labelled {}", labels, e);
        }
    }

    /**
     * Docker refuses while a container is still being removed from it, such as a sandbox that ended
     * its lifetime and is removing itself, so it tries a few times.
     */
    private void removeNetwork(String id) {
        for (int attempt = 1; attempt <= REMOVE_ATTEMPTS; attempt++) {
            try {
                docker.removeNetworkCmd(id).exec();
                return;
            } catch (NotFoundException e) {
                return;
            } catch (DockerException e) {
                if (attempt == REMOVE_ATTEMPTS) {
                    log.warn("Could not remove network {}. The worker removes it when it starts again.", id, e);
                    return;
                }
            } catch (RuntimeException e) {
                log.warn("Could not remove network {}", id, e);
                return;
            }
            try {
                Thread.sleep(REMOVE_PAUSE_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
