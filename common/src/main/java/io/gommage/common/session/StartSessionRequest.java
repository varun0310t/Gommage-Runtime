package io.gommage.common.session;

import java.util.UUID;

/**
 * Sent once the API has stored the session as STARTING on this worker.
 *
 * @param cpuMillicores in thousandths of a core
 * @param memoryMb for its programs. /workspace is held in memory too, so the container gets
 *     workspaceMb more.
 * @param processes processes and threads, against fork bombs
 */
public record StartSessionRequest(
        UUID sessionId,
        String environment,
        int cpuMillicores,
        int memoryMb,
        int workspaceMb,
        int processes,
        int idleTimeoutSec,
        int maxLifetimeSec) {
}
