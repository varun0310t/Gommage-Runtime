package io.gommage.sandbox;

import io.gommage.common.session.NetworkLevel;
import java.util.List;
import java.util.UUID;

/**
 * @param workerId labels the container and names its folder on the host, so the worker finds what
 *     it left behind after a crash. Must follow {@link WorkerIds#RULE}.
 * @param network anything but OFF gets the session a sealed network of its own
 * @param allowedHosts only for an ALLOWLIST network
 * @param cpuMillicores in thousandths of a core
 * @param memoryMb for its programs. /workspace is held in memory too, so the container's limit is
 *     memoryMb plus workspaceMb.
 * @param processes processes and threads, against fork bombs
 * @param lifetimeSec then the container stops and removes itself, whatever else happens: a
 *     backstop, as the caller normally ends the session sooner
 */
public record SessionSpec(
        UUID sessionId,
        String workerId,
        String environment,
        NetworkLevel network,
        List<String> allowedHosts,
        int cpuMillicores,
        int memoryMb,
        int workspaceMb,
        int processes,
        int lifetimeSec) {

    public SessionSpec {
        network = network == null ? NetworkLevel.OFF : network;
        allowedHosts = allowedHosts == null ? List.of() : List.copyOf(allowedHosts);
    }
}
