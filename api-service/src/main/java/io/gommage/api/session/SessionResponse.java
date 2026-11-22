package io.gommage.api.session;

import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.jobstore.Session;
import java.time.Instant;
import java.util.UUID;

/**
 * A session as the client sees it, in the answers to create and GET. endedAt and endReason are
 * set once the session has ended. expiresAt is when it ends at the latest.
 */
public record SessionResponse(
        UUID id,
        SessionStatus status,
        String environment,
        Limits limits,
        Instant createdAt,
        Instant expiresAt,
        Instant lastUsedAt,
        Instant endedAt,
        SessionEndReason endReason) {

    public record Limits(int cpuMillicores, int memoryMb, int idleTimeoutSec, int maxLifetimeSec) {
    }

    static SessionResponse from(Session session) {
        return new SessionResponse(
                session.getId(),
                session.getStatus(),
                session.getEnvironment(),
                new Limits(
                        session.getCpuMillicores(),
                        session.getMemoryMb(),
                        session.getIdleTimeoutSec(),
                        session.getMaxLifetimeSec()),
                session.getCreatedAt(),
                session.expiresAt(),
                session.getLastUsedAt(),
                session.getEndedAt(),
                session.getEndReason());
    }
}
