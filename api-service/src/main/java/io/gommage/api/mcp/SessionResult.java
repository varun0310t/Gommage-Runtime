package io.gommage.api.mcp;

import io.gommage.common.session.NetworkLevel;
import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.jobstore.Session;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * An ended session has only its id, status, createdBy, times and endReason. Null fields are left out
 * of the answer.
 *
 * @param network what the session's code may reach
 * @param allowedHosts the only hosts it may reach, for an ALLOWLIST network
 * @param createdBy the name of the key it was started with
 * @param expiresAt when the session ends at the latest
 * @param filesUrl GET it for the listing, and GET or PUT filesUrl/path for one file
 * @param filesKey opens filesUrl and nothing else, so the model may see it
 */
public record SessionResult(
        UUID sessionId,
        SessionStatus status,
        String environment,
        Set<String> languages,
        NetworkLevel network,
        List<String> allowedHosts,
        String size,
        Integer cpuMillicores,
        Integer memoryMb,
        Integer workspaceMb,
        Integer processes,
        Integer idleTimeoutSec,
        Integer maxLifetimeSec,
        String createdBy,
        Instant createdAt,
        Instant expiresAt,
        String filesUrl,
        String filesKey,
        Instant endedAt,
        SessionEndReason endReason) {

    static SessionResult of(Session session, Set<String> languages, String filesUrl) {
        if (session.getStatus().isFinal()) {
            return new SessionResult(session.getId(), session.getStatus(), null, null, null, null, null, null, null,
                    null, null, null, null, session.getCreatedBy(), session.getCreatedAt(), null, null, null,
                    session.getEndedAt(), session.getEndReason());
        }
        return new SessionResult(
                session.getId(),
                session.getStatus(),
                session.getEnvironment(),
                languages,
                session.getNetwork(),
                session.getAllowedHosts(),
                session.getSize(),
                session.getCpuMillicores(),
                session.getMemoryMb(),
                session.getWorkspaceMb(),
                session.getProcesses(),
                session.getIdleTimeoutSec(),
                session.getMaxLifetimeSec(),
                session.getCreatedBy(),
                session.getCreatedAt(),
                session.expiresAt(),
                filesUrl,
                session.getFilesKey(),
                null,
                null);
    }
}
