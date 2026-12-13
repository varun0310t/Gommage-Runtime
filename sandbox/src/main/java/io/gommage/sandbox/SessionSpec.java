package io.gommage.sandbox;

import java.util.UUID;

/**
 * @param workerId labels the container and names its folder on the host, so the worker finds what
 *     it left behind after a crash. Must follow {@link WorkerIds#RULE}.
 * @param cpuMillicores in thousandths of a core
 * @param memoryMb including the files in /workspace
 * @param lifetimeSec then the container stops and removes itself, whatever else happens: a
 *     backstop, as the caller normally ends the session sooner
 */
public record SessionSpec(
        UUID sessionId, String workerId, String environment, int cpuMillicores, int memoryMb, int lifetimeSec) {
}
