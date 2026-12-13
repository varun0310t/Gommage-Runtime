package io.gommage.api.session;

import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The gommage.sessions settings in application.yaml: what a session and its execs may ask for.
 * When a worker counts as gone is in {@link io.gommage.api.worker.WorkersProperties}.
 *
 * @param environments each environment a session can be started as, with the exec languages it
 *     runs. A worker needs a matching entry under gommage.sandbox.sessions.environments.
 * @param maxCodeBytes the largest code one exec may send, in UTF-8 bytes
 * @param maxWaitingExecs how many execs a worker lets wait in one session, as set on the workers.
 *     Only used here to work out how long an exec may take to answer.
 * @param maxFileMb the largest file one upload may be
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

    /** An exec's time limit when it asks for none, and the most it may ask for. */
    public record ExecTimeout(int defaultSec, int maxSec) {
    }
}
