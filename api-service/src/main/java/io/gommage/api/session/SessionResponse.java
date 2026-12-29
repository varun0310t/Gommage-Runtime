package io.gommage.api.session;

import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.jobstore.Session;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * endedAt and endReason are null until the session has ended. expiresAt is when it ends at the
 * latest. size is null for a session from before sizes. allowedHosts is empty unless the network is
 * ALLOWLIST.
 *
 * @param createdBy the name of the key it was started with. Null for a session from before there were keys.
 */
public record SessionResponse(
        UUID id,
        SessionStatus status,
        String environment,
        NetworkLevel network,
        List<String> allowedHosts,
        String size,
        Limits limits,
        String createdBy,
        Instant createdAt,
        Instant expiresAt,
        Instant lastUsedAt,
        Instant endedAt,
        SessionEndReason endReason) {

    /** The numbers the session got from its size, and its times. */
    public record Limits(
            int cpuMillicores, int memoryMb, int workspaceMb, int processes, int idleTimeoutSec, int maxLifetimeSec) {
    }

    static SessionResponse from(Session session) {
        return new SessionResponse(
                session.getId(),
                session.getStatus(),
                session.getEnvironment(),
                session.getNetwork(),
                session.getAllowedHosts(),
                session.getSize(),
                new Limits(
                        session.getCpuMillicores(),
                        session.getMemoryMb(),
                        session.getWorkspaceMb(),
                        session.getProcesses(),
                        session.getIdleTimeoutSec(),
                        session.getMaxLifetimeSec()),
                session.getCreatedBy(),
                session.getCreatedAt(),
                session.expiresAt(),
                session.getLastUsedAt(),
                session.getEndedAt(),
                session.getEndReason());
    }
}
