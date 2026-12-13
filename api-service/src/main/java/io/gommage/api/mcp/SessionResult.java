package io.gommage.api.mcp;

import io.gommage.common.session.SessionEndReason;
import io.gommage.common.session.SessionStatus;
import io.gommage.jobstore.Session;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * What start_session and end_session answer with.
 *
 * <p>A session that has not ended comes with what the agent needs to use it: the languages
 * run_in_session takes in it, its limits, when it ends at the latest, and where its files are. An
 * ended session comes with only its id, its status and why it ended. Fields that do not apply are
 * null, and are left out of the answer.
 *
 * @param languages the languages run_in_session takes in this session, such as python and shell
 * @param expiresAt when the session ends at the latest, after maxLifetimeSec
 * @param filesUrl the REST address of the session's files: GET it for the listing, GET or PUT
 *     filesUrl/path to download or upload one file
 */
public record SessionResult(
        UUID sessionId,
        SessionStatus status,
        String environment,
        Set<String> languages,
        Integer cpuMillicores,
        Integer memoryMb,
        Integer idleTimeoutSec,
        Integer maxLifetimeSec,
        Instant expiresAt,
        String filesUrl,
        SessionEndReason endReason) {

    static SessionResult of(Session session, Set<String> languages, String filesUrl) {
        if (session.getStatus().isFinal()) {
            return new SessionResult(session.getId(), session.getStatus(), null, null, null, null, null, null, null,
                    null, session.getEndReason());
        }
        return new SessionResult(
                session.getId(),
                session.getStatus(),
                session.getEnvironment(),
                languages,
                session.getCpuMillicores(),
                session.getMemoryMb(),
                session.getIdleTimeoutSec(),
                session.getMaxLifetimeSec(),
                session.expiresAt(),
                filesUrl,
                null);
    }
}
