package io.gommage.sandbox;

import java.util.UUID;

/**
 * Everything the sandbox needs to start a session.
 *
 * @param workerId the worker that holds the session. Put on the container as a label, and names
 *     the worker's folder on the host, so a worker can find what it left behind after a crash.
 *     Must follow {@link WorkerIds#RULE}.
 * @param environment the name of an environment under gommage.sandbox.sessions.environments
 * @param cpuMillicores CPU limit for the whole session, in thousandths of one core
 * @param memoryMb memory limit for the whole session, including what /workspace holds
 * @param lifetimeSec after this many seconds the container stops and removes itself, whatever
 *     else happens. A backstop: the caller normally ends the session earlier.
 */
public record SessionSpec(
        UUID sessionId, String workerId, String environment, int cpuMillicores, int memoryMb, int lifetimeSec) {
}
