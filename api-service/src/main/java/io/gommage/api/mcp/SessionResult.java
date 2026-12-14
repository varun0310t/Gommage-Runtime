package io.gommage.api.mcp;

import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.jobstore.Session;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * An ended session has only its id, status and endReason. Null fields are left out of the answer.
 *
 * @param expiresAt when the session ends at the latest
 * @param filesUrl GET it for the listing, and GET or PUT filesUrl/path for one file
 */
public record SessionResult(
        UUID sessionId,
        SessionStatus status,
        String environment,
        Set<String> languages,
        String size,
        Integer cpuMillicores,
        Integer memoryMb,
        Integer workspaceMb,
        Integer processes,
        Integer idleTimeoutSec,
        Integer maxLifetimeSec,
        Instant expiresAt,
        String filesUrl,
        SessionEndReason endReason) {

    static SessionResult of(Session session, Set<String> languages, String filesUrl) {
        if (session.getStatus().isFinal()) {
            return new SessionResult(session.getId(), session.getStatus(), null, null, null, null, null, null, null,
                    null, null, null, null, session.getEndReason());
        }
        return new SessionResult(
                session.getId(),
                session.getStatus(),
                session.getEnvironment(),
                languages,
                session.getSize(),
                session.getCpuMillicores(),
                session.getMemoryMb(),
                session.getWorkspaceMb(),
                session.getProcesses(),
                session.getIdleTimeoutSec(),
                session.getMaxLifetimeSec(),
                session.expiresAt(),
                filesUrl,
                null);
    }
}
