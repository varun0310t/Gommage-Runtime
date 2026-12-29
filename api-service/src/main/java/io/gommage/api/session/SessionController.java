package io.gommage.api.session;

import io.gommage.api.auth.Caller;
import io.gommage.common.session.ExecResult;
import io.gommage.common.session.SessionStatus;
import io.gommage.common.session.WorkspaceFile;
import io.gommage.common.session.WorkspaceListing;
import io.gommage.common.session.WorkspacePaths;
import io.gommage.jobstore.Session;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.DisconnectedClientHelper;

@RestController
@RequestMapping("/api/v1/sessions")
public class SessionController {

    private static final Logger log = LoggerFactory.getLogger(SessionController.class);

    private final SessionService sessionService;

    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    /** 201 once its container runs. */
    @PostMapping
    public ResponseEntity<SessionResponse> create(@Valid @RequestBody CreateSessionRequest request) {
        Session session = sessionService.create(Caller.current(), request);
        return ResponseEntity.created(URI.create("/api/v1/sessions/" + session.getId()))
                .body(SessionResponse.from(session));
    }

    /** What a session can be started at, in the order they are configured, and the default. */
    @GetMapping("/sizes")
    public SessionSizes sizes() {
        return sessionService.sizes();
    }

    /** What a session can be started in, sorted by name, with what each may reach. */
    @GetMapping("/environments")
    public List<SessionEnvironment> environments() {
        return sessionService.environments();
    }

    @GetMapping("/{id}")
    public SessionResponse get(@PathVariable UUID id) {
        return SessionResponse.from(sessionService.get(Caller.current(), id));
    }

    @GetMapping
    public SessionListResponse list(
            @RequestParam(required = false) SessionStatus status,
            @RequestParam(defaultValue = "0") @Min(0) @Max(1_000_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return SessionListResponse.from(sessionService.list(Caller.current(), status, page, size));
    }

    /** Answers once the exec has ended. An exec sent while another runs waits for its turn first. */
    @PostMapping("/{id}/exec")
    public ExecResult exec(@PathVariable UUID id, @Valid @RequestBody SessionExecRequest request) {
        return sessionService.exec(Caller.current(), id, request);
    }

    /** 204, also for a session that has already ended. */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        sessionService.delete(Caller.current(), id);
        return ResponseEntity.noContent().build();
    }

    /** At most 1,000 entries. */
    @GetMapping("/{id}/files")
    public WorkspaceListing listFiles(@PathVariable UUID id) {
        return sessionService.listFiles(Caller.current(), id);
    }

    /** As an attachment, with a content type from its name. */
    @GetMapping("/{id}/files/{*path}")
    public void download(@PathVariable UUID id, @PathVariable String path, HttpServletResponse response) {
        String file = WorkspacePaths.normalize(relative(path));
        sessionService.download(Caller.current(), id, file, (size, content) -> {
            send(id, file, size, content, response);
            return null;
        });
    }

    /** 201. Creates the file's folders, and replaces a file already there. */
    @PutMapping("/{id}/files/{*path}")
    public ResponseEntity<WorkspaceFile> upload(
            @PathVariable UUID id, @PathVariable String path, HttpServletRequest request) throws IOException {
        WorkspaceFile file = sessionService.upload(
                Caller.current(), id, relative(path), request.getContentLengthLong(), request.getInputStream());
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
