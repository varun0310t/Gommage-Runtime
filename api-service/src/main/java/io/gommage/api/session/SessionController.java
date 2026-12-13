package io.gommage.api.session;

import io.gommage.common.session.ExecResult;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import io.gommage.common.session.WorkspacePaths;
import io.gommage.jobstore.Session;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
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

/**
 * Sessions: sandboxes that stay alive between execs, so the files one exec writes in /workspace
 * are there for the next. Errors are problem responses, see the API's exception handler.
 */
@RestController
@RequestMapping("/api/v1/sessions")
public class SessionController {

    private static final Logger log = LoggerFactory.getLogger(SessionController.class);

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

    /** The files and folders in the session's /workspace, at most 1,000. */
    @GetMapping("/{id}/files")
    public WorkspaceListing listFiles(@PathVariable UUID id) {
        return sessionService.listFiles(id);
    }

    /** Downloads one file from /workspace, as an attachment with a content type from its name. */
    @GetMapping("/{id}/files/{*path}")
    public void download(@PathVariable UUID id, @PathVariable String path, HttpServletResponse response) {
        String file = WorkspacePaths.normalize(relative(path));
        sessionService.download(id, file, (size, content) -> {
            send(id, file, size, content, response);
            return null;
        });
    }

    /** Uploads the request body as one file in /workspace, creating its folders. 201. */
    @PutMapping("/{id}/files/{*path}")
    public ResponseEntity<WorkspaceFile> upload(
            @PathVariable UUID id, @PathVariable String path, HttpServletRequest request) throws IOException {
        WorkspaceFile file = sessionService.upload(
                id, relative(path), request.getContentLengthLong(), request.getInputStream());
        return ResponseEntity.status(HttpStatus.CREATED).body(file);
    }

    private static void send(UUID id, String file, long size, InputStream content, HttpServletResponse response) {
        String name = file.substring(file.lastIndexOf('/') + 1);
        response.setContentType(
                MediaTypeFactory.getMediaType(name).orElse(MediaType.APPLICATION_OCTET_STREAM).toString());
        if (size >= 0) {
            response.setContentLengthLong(size);
        }
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, attachment(name));
        // So a browser never shows a file the code wrote, such as an HTML page, as a page of this API.
        response.setHeader("X-Content-Type-Options", "nosniff");
        // The status and length go out before the file, so a download that breaks off can only be
        // told by ending the connection early. The client then gets fewer bytes than promised.
        response.setHeader(HttpHeaders.CONNECTION, "close");
        try {
            content.transferTo(response.getOutputStream());
        } catch (IOException e) {
            if (DisconnectedClientHelper.isClientDisconnectedException(e)) {
                log.debug("The client stopped the download of {} from session {}", file, id);
            } else {
                log.warn("The download of {} from session {} was cut short: {}", file, id, e.getMessage());
            }
        }
    }

    private static String attachment(String name) {
        ContentDisposition.Builder attachment = ContentDisposition.attachment();
        if (StandardCharsets.US_ASCII.newEncoder().canEncode(name)) {
            return attachment.filename(name).build().toString();
        }
        return attachment.filename(name, StandardCharsets.UTF_8).build().toString();
    }

    /** {*path} keeps the slash in front of the path. */
    private static String relative(String path) {
        return path.startsWith("/") ? path.substring(1) : path;
    }
}
