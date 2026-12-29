package io.gommage.api.mcp;

import java.util.List;
import org.springframework.data.domain.Page;

/**
 * One page of sessions, each as start_session answers: an agent that goes on in a session another
 * one started has not seen that answer.
 */
public record SessionListResult(List<SessionResult> sessions, int page, int totalPages, long totalSessions) {

    static SessionListResult of(Page<SessionResult> sessions) {
        return new SessionListResult(
                sessions.getContent(), sessions.getNumber(), sessions.getTotalPages(), sessions.getTotalElements());
    }
}
