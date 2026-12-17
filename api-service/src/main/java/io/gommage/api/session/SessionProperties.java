package io.gommage.api.session;

import io.gommage.common.session.AllowedHosts;
import io.gommage.common.session.NetworkLevel;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param environments a worker needs a matching entry under gommage.sandbox.sessions.environments
 * @param sizes in the order they are listed to clients
 * @param maxCodeBytes in UTF-8 bytes
 * @param maxWaitingExecs as set on the workers. Only used to work out how long an exec may take to
 *     answer.
 */
@ConfigurationProperties("gommage.sessions")
public record SessionProperties(
        Map<String, Environment> environments,
        Map<String, Size> sizes,
        String defaultSize,
        int maxCodeBytes,
        Limits defaultLimits,
        Limits maxLimits,
        ExecTimeout execTimeout,
        int maxWaitingExecs,
        int maxFileMb) {

    public SessionProperties {
        Map<String, Environment> checked = new LinkedHashMap<>();
        if (environments != null) {
            environments.forEach((name, environment) -> {
                try {
                    checked.put(name, environment.withHosts(
                            AllowedHosts.checked(environment.network(), environment.allowedHosts())));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("gommage.sessions.environments." + name + ": " + e.getMessage(), e);
                }
            });
        }
        environments = Collections.unmodifiableMap(checked);
        sizes = sizes == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(sizes));
        sizes.forEach((name, size) -> {
            if (size.cpuMillicores() < 1 || size.memoryMb() < 1 || size.workspaceMb() < 1 || size.processes() < 1) {
                throw new IllegalArgumentException("gommage.sessions.sizes." + name
                        + ": cpu-millicores, memory-mb, workspace-mb and processes must all be at least 1");
            }
        });
        if (defaultSize == null || !sizes.containsKey(defaultSize)) {
            throw new IllegalArgumentException("gommage.sessions.default-size must be one of " + sizes.keySet()
                    + ", but was: " + defaultSize);
        }
    }

    /**
     * What runs in a session, and what it may reach. A session keeps the network it started with.
     *
     * @param languages its exec languages
     * @param network OFF when not set
     * @param allowedHosts only for an ALLOWLIST network, such as pypi.org or *.example.com
     */
    public record Environment(Set<String> languages, NetworkLevel network, List<String> allowedHosts) {

        public Environment {
            languages = languages == null ? Set.of() : Set.copyOf(languages);
            network = network == null ? NetworkLevel.OFF : network;
            allowedHosts = allowedHosts == null ? List.of() : allowedHosts;
        }

        Environment withHosts(List<String> hosts) {
            return new Environment(languages, network, hosts);
        }
    }

    /**
     * @param cpuMillicores in thousandths of a core
     * @param memoryMb for the session's programs. /workspace is held in memory too, so a session
     *     takes memoryMb plus workspaceMb of its worker's memory.
     * @param processes processes and threads, against fork bombs
     */
    public record Size(int cpuMillicores, int memoryMb, int workspaceMb, int processes) {
    }

    public record Limits(int idleTimeoutSec, int maxLifetimeSec) {
    }

    public record ExecTimeout(int defaultSec, int maxSec) {
    }
}
