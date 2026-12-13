package io.gommage.sandbox;

import java.util.UUID;

/**
 * @param workerId as for {@link SessionSpec}
 * @param stdin null for none
 * @param cpuMillicores in thousandths of a core
 */
public record JobSpec(
        UUID jobId,
        String workerId,
        String language,
        String code,
        String stdin,
        int cpuMillicores,
        int memoryMb,
        int timeoutSec) {
}
