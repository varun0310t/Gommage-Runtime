package io.gommage.common.session;

import java.util.List;
import java.util.UUID;

/**
 * Sent once the API has stored the session as STARTING on this worker.
 *
 * @param network what the session's code may reach. Null counts as OFF.
 * @param allowedHosts only for an ALLOWLIST network
 * @param cpuMillicores in thousandths of a core
 * @param memoryMb for its programs. /workspace is held in memory too, so the container gets
 *     workspaceMb more.
 * @param processes processes and threads, against fork bombs
 */
public record StartSessionRequest(
        UUID sessionId,
        String environment,
        NetworkLevel network,
        List<String> allowedHosts,
        int cpuMillicores,
        int memoryMb,
        int workspaceMb,
        int processes,
        int idleTimeoutSec,
        int maxLifetimeSec) {

    public StartSessionRequest {
        network = network == null ? NetworkLevel.OFF : network;
        allowedHosts = allowedHosts == null ? List.of() : List.copyOf(allowedHosts);
    }
}
