package io.gommage.common.session;

import java.util.UUID;

/**
 * Sent once the API has stored the session as STARTING on this worker.
 *
 * @param cpuMillicores in thousandths of a core
 * @param memoryMb including the files in /workspace
 */
public record StartSessionRequest(
        UUID sessionId, String environment, int cpuMillicores, int memoryMb, int idleTimeoutSec, int maxLifetimeSec) {
}
