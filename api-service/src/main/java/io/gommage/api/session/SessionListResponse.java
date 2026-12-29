package io.gommage.api.session;

import io.gommage.jobstore.Session;
import java.util.List;
import org.springframework.data.domain.Page;

/** Each session whole, as GET /{id} shows it. Unlike a job, it has nothing large to leave out. */
public record SessionListResponse(
        List<SessionResponse> sessions, int page, int size, long totalSessions, int totalPages) {

    public static SessionListResponse from(Page<Session> sessions) {
        return new SessionListResponse(
                sessions.getContent().stream().map(SessionResponse::from).toList(),
                sessions.getNumber(),
                sessions.getSize(),
                sessions.getTotalElements(),
                sessions.getTotalPages());
    }
}
