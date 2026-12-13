package io.gommage.api.session;

import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param environments a worker needs a matching entry under gommage.sandbox.sessions.environments
 * @param maxCodeBytes in UTF-8 bytes
 * @param maxWaitingExecs as set on the workers. Only used to work out how long an exec may take to
 *     answer.
 */
@ConfigurationProperties("gommage.sessions")
public record SessionProperties(
        Map<String, Set<String>> environments,
        int maxCodeBytes,
        Limits defaultLimits,
        Limits maxLimits,
        ExecTimeout execTimeout,
        int maxWaitingExecs,
        int maxFileMb) {

    public record Limits(int cpuMillicores, int memoryMb, int idleTimeoutSec, int maxLifetimeSec) {
    }

    public record ExecTimeout(int defaultSec, int maxSec) {
    }
}
