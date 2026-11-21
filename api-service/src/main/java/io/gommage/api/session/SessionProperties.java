package io.gommage.api.session;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The gommage.sessions settings in application.yaml: what a session and its execs may ask for, and
 * when a worker counts as gone.
 *
 * @param environments each environment a session can be started as, with the exec languages it
 *     runs. A worker needs a matching entry under gommage.sandbox.sessions.environments.
 * @param maxCodeBytes the largest code one exec may send, in UTF-8 bytes
 * @param maxWaitingExecs how many execs a worker lets wait in one session, as set on the workers.
 *     Only used here to work out how long an exec may take to answer.
 * @param workerGoneAfter a worker whose heartbeat is older than this counts as gone, and its
 *     sessions end as WORKER_LOST
 * @param lostWorkerCheckEvery how often the sessions of gone workers are looked for
 */
@ConfigurationProperties("gommage.sessions")
public record SessionProperties(
        Map<String, Set<String>> environments,
        int maxCodeBytes,
        Limits defaultLimits,
        Limits maxLimits,
        ExecTimeout execTimeout,
        int maxWaitingExecs,
        Duration workerGoneAfter,
        Duration lostWorkerCheckEvery) {

    public record Limits(int cpuMillicores, int memoryMb, int idleTimeoutSec, int maxLifetimeSec) {
    }

    /** An exec's time limit when it asks for none, and the most it may ask for. */
    public record ExecTimeout(int defaultSec, int maxSec) {
    }
}
