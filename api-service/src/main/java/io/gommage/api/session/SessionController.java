package io.gommage.api.session;

import io.gommage.common.session.ExecResult;
import io.gommage.jobstore.Session;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sessions: sandboxes that stay alive between execs, so the files one exec writes in /workspace
 * are there for the next. Errors are problem responses, see the API's exception handler.
 */
@RestController
@RequestMapping("/api/v1/sessions")
public class SessionController {

    private final SessionService sessionService;

    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    /** Starts a session and answers 201 once its container runs. */
    @PostMapping
    public ResponseEntity<SessionResponse> create(@Valid @RequestBody CreateSessionRequest request) {
        Session session = sessionService.create(request);
        return ResponseEntity.created(URI.create("/api/v1/sessions/" + session.getId()))
                .body(SessionResponse.from(session));
    }

    @GetMapping("/{id}")
    public SessionResponse get(@PathVariable UUID id) {
        return SessionResponse.from(sessionService.get(id));
    }

    /**
     * Runs one exec and answers once it has ended, with its exit code and output. An exec sent
     * while another runs in the session waits for its turn first.
     */
    @PostMapping("/{id}/exec")
    public ExecResult exec(@PathVariable UUID id, @Valid @RequestBody SessionExecRequest request) {
        return sessionService.exec(id, request);
    }

    /** Ends the session and removes its container. 204, also for a session that has already ended. */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        sessionService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
