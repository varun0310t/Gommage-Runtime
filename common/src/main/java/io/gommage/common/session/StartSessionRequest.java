package io.gommage.common.session;

import java.util.UUID;

/**
 * What the API sends a worker to start a session on it. The API has already inserted the
 * session's row as STARTING with that worker's id.
 *
 * @param environment the name of an environment the worker has, such as "python"
 * @param cpuMillicores CPU limit for the whole session, in thousandths of one core
 * @param memoryMb memory limit for the whole session, including what /workspace holds
 * @param idleTimeoutSec the worker ends the session when no exec has run for this long
 * @param maxLifetimeSec the worker ends the session this long after it started, busy or not
 */
public record StartSessionRequest(
        UUID sessionId, String environment, int cpuMillicores, int memoryMb, int idleTimeoutSec, int maxLifetimeSec) {
}
