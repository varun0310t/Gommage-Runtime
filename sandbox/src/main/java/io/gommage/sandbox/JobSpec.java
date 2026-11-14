package io.gommage.sandbox;

import java.util.UUID;

/**
 * Everything the sandbox needs to run one job.
 *
 * @param stdin text the code can read from standard input; null means none
 * @param cpuMillicores CPU limit in thousandths of one core, so 500 is half a core and 2000 is two
 */
public record JobSpec(
        UUID jobId, String language, String code, String stdin, int cpuMillicores, int memoryMb, int timeoutSec) {
}
