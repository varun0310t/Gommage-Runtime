package io.gommage.worker.session;

import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.common.session.StartSessionResponse;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The sessions part of this worker's internal port. Only the API calls it; clients never reach a
 * worker. Errors are problem responses, see {@link SessionExceptionHandler}.
 */
@RestController
@RequestMapping("/internal/sessions")
class SessionController {

    private final Sessions sessions;

    SessionController(Sessions sessions) {
        this.sessions = sessions;
    }

    /**
     * Starts the session's container and holds the session. 201 with the container id; 400 for an
     * unknown environment; 503 when this worker already holds max-sessions; 500 when the container
     * could not start.
     */
    @PostMapping
    ResponseEntity<StartSessionResponse> start(@RequestBody StartSessionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sessions.start(request));
    }

    /**
     * Waits its turn, runs the exec and answers when it has ended. 200 with the result; 400 for an
     * unknown exec language; 404 when this worker does not hold the session; 409 when the session
     * has ended, naming the reason; 429 when max-waiting-execs are already waiting.
     */
    @PostMapping("/{id}/exec")
    ExecResult exec(@PathVariable UUID id, @RequestBody ExecRequest request) {
        return sessions.exec(id, request);
    }

    /** Removes the container and forgets the session. 204, also when the session is unknown. */
    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        sessions.delete(id);
        return ResponseEntity.noContent().build();
    }
}
