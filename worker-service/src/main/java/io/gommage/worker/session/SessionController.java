package io.gommage.worker.session;

import io.gommage.common.session.ExecRequest;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.StartSessionRequest;
import io.gommage.common.session.StartSessionResponse;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.DisconnectedClientHelper;

/** Only the API calls it. */
@RestController
@RequestMapping("/internal/sessions")
class SessionController {

    private static final Logger log = LoggerFactory.getLogger(SessionController.class);

    private final Sessions sessions;

    SessionController(Sessions sessions) {
        this.sessions = sessions;
    }

    /** 201; 400 for an unknown environment; 503 when full; 500 when the container could not start. */
    @PostMapping
    ResponseEntity<StartSessionResponse> start(@RequestBody StartSessionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sessions.start(request));
    }

    /**
     * Waits its turn and answers once the exec has ended. 400 for an unknown language; 404 when this
     * worker does not hold the session; 409 when it has ended, naming the reason; 429 when
     * max-waiting-execs are already waiting.
     */
    @PostMapping("/{id}/exec")
    ExecResult exec(@PathVariable UUID id, @RequestBody ExecRequest request) {
        return sessions.exec(id, request);
    }

    /** 204, also when the session is unknown. */
    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        sessions.delete(id);
        return ResponseEntity.noContent().build();
    }

    /** 404 and 409 as for an exec. */
    @GetMapping("/{id}/files")
    WorkspaceListing listFiles(@PathVariable UUID id) {
        return sessions.listFiles(id);
    }

    /** 404 naming the path when there is no file there; 400 for a path that breaks the rules. */
    @GetMapping("/{id}/files/{*path}")
    void download(@PathVariable UUID id, @PathVariable String path, HttpServletResponse response) {
        WorkspaceFile file = sessions.fileInfo(id, relative(path));
        response.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
        response.setContentLengthLong(file.size());
        // The status and length may already be sent when reading fails, so the only way left to
        // tell the client is to end the connection early. It then gets fewer bytes than promised.
        response.setHeader(HttpHeaders.CONNECTION, "close");
        try {
            sessions.readFile(id, file, response.getOutputStream());
        } catch (IOException | RuntimeException e) {
            // As when the API's get_file stops reading a file too large to show.
            if (DisconnectedClientHelper.isClientDisconnectedException(e)) {
                log.debug("The client stopped the download of {} from session {}", file.path(), id);
            } else {
                log.warn("The download of {} from session {} was cut short: {}", file.path(), id, e.getMessage());
            }
        }
    }

    /** 201; 400 for a bad path or a folder in the way; 413 when it does not fit. */
    @PutMapping("/{id}/files/{*path}")
    ResponseEntity<WorkspaceFile> upload(@PathVariable UUID id, @PathVariable String path, InputStream content) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sessions.writeFile(id, relative(path), content));
    }

    /** {*path} keeps the slash in front of the path. */
    private static String relative(String path) {
        return path.startsWith("/") ? path.substring(1) : path;
    }
}
