package io.gommage.sandbox;

import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.LogConfig;
import com.github.dockerjava.api.model.Ulimit;
import java.util.List;
import java.util.Map;

/**
 * The restrictions every sandbox container gets, whether it runs one job or holds a session. Kept
 * in one place so the two kinds of container can never drift apart.
 */
final class ContainerRestrictions {

    /** "nobody". Also the image's default; set again so the image cannot weaken it. */
    static final String UNPRIVILEGED_USER = "65534:65534";

    private ContainerRestrictions() {
    }

    /**
     * No network, a read-only filesystem, no Linux capabilities, no way to gain privileges, and
     * limits on memory, CPU, processes, open files and Docker's copy of the output. The caller
     * adds the mounts.
     */
    static HostConfig hostConfig(SandboxProperties properties, int cpuMillicores, int memoryMb) {
        long memoryBytes = memoryMb * 1024L * 1024L;
        return HostConfig.newHostConfig()
                .withMemory(memoryBytes)
                // Memory plus swap. Equal to the memory limit, so the container gets no swap at all.
                .withMemorySwap(memoryBytes)
                // Docker counts CPU in billionths of a core.
                .withNanoCPUs(cpuMillicores * 1_000_000L)
                .withPidsLimit((long) properties.pidsLimit())
                .withUlimits(List.of(
                        new Ulimit("nofile", (long) properties.openFilesLimit(), (long) properties.openFilesLimit())))
                .withNetworkMode("none")
                .withReadonlyRootfs(true)
                .withCapDrop(Capability.ALL)
                .withSecurityOpts(List.of("no-new-privileges"))
                // Docker keeps a copy of the output on disk. Without a cap, code that prints without
                // end would fill the disk, even though only the first part is kept by the sandbox.
                .withLogConfig(new LogConfig(LogConfig.LoggingType.JSON_FILE, Map.of("max-size", "8m", "max-file", "1")));
    }
}
