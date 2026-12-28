package io.gommage.api.mcp;

import io.gommage.api.auth.Caller;
import io.gommage.api.session.CreateSessionRequest;
import io.gommage.api.session.SessionExecRequest;
import io.gommage.api.session.SessionProperties;
import io.gommage.api.session.SessionService;
import io.gommage.common.session.SessionStatus;
import io.gommage.common.session.WorkspacePaths;
import io.gommage.jobstore.Session;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Content;
import io.modelcontextprotocol.spec.McpSchema.ImageContent;
import io.modelcontextprotocol.spec.McpSchema.ResourceLink;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Set up the way {@link JobTools} describes. Tool answers go through the model's context as text,
 * so the bytes of a file the model need not see go over the REST API instead, from the links these
 * tools give.
 */
@Component
public class SessionTools {

    /** The environment of a session that asks for none. The REST API has no default: it needs one. */
    private static final String DEFAULT_ENVIRONMENT = "python";

    static final int MAX_IMAGE_MB = 1;

    /** Small, because the text goes into the model's context. */
    static final int MAX_TEXT_KB = 64;

    private static final int MAX_IMAGE_BYTES = MAX_IMAGE_MB * 1024 * 1024;
    private static final int MAX_TEXT_BYTES = MAX_TEXT_KB * 1024;

    /** What starts a file of each image type the models take. */
    private static final Map<String, byte[]> IMAGE_SIGNATURES = Map.of(
            "image/png", new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'},
            "image/jpeg", new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF},
            "image/gif", new byte[] {'G', 'I', 'F', '8'});

    private final SessionService sessionService;
    private final SessionProperties properties;
    private final ToolResults results;

    public SessionTools(SessionService sessionService, SessionProperties properties, ToolResults results) {
        this.sessionService = sessionService;
        this.properties = properties;
        this.results = results;
    }

    /** The hints: every call starts a new session, and it changes nothing that is there already. */
    @McpTool(
            name = "start_session",
            description = """
                    Starts a session: a sandbox that keeps running between runs, so the files one \
                    run_in_session writes in /workspace are there for the next. Answers with the \
                    sessionId, the languages run_in_session takes in it, what it may reach on the \
                    network, its size and its limits. Also with filesUrl, where its files are \
                    downloaded and uploaded, and filesKey, the bearer token for it. Call end_session \
                    when done with it.""",
            annotations = @McpAnnotations(
                    title = "Start a session",
                    readOnlyHint = false,
                    destructiveHint = false,
                    idempotentHint = false,
                    openWorldHint = false))
    public CallToolResult startSession(
            @McpToolParam(required = false, description = "What the session runs and what it may reach "
                    + "on the network: one of the environments the server's instructions list, such as python. "
                    + "Pick one with network access when the code must download something, such as a package. "
                    + "python if left out")
                    String environment,
            @McpToolParam(required = false, description = "How big the session is: one of the sizes the "
                    + "server's instructions list, such as small. The server's default size if left out")
                    String size,
            @McpToolParam(required = false, description = "How many seconds the session may go without a run "
                    + "before it ends. The server default if left out")
                    Integer idleTimeoutSec,
            @McpToolParam(required = false, description = "How many seconds after it starts the session ends "
                    + "at the latest. The server default if left out")
                    Integer maxLifetimeSec) {
        CreateSessionRequest request = new CreateSessionRequest(
                environment == null ? DEFAULT_ENVIRONMENT : environment,
                size,
                new CreateSessionRequest.Limits(idleTimeoutSec, maxLifetimeSec));
        return results.answer(() -> resultOf(sessionService.create(Caller.current(), results.validated(request))));
    }

    /** The hints: the code can change or delete the files earlier runs left, so it may destroy data. */
    @McpTool(
            name = "run_in_session",
            description = """
                    Runs code in a session and answers when it has ended, as run_code does: its \
                    status, exitCode, stdout and stderr. The code runs in /workspace, where the files \
                    of the session's earlier runs are. Runs in one session take turns: one sent while \
                    another runs waits for it.""",
            annotations = @McpAnnotations(
                    title = "Run code in a session",
                    readOnlyHint = false,
                    destructiveHint = true,
                    idempotentHint = false,
                    openWorldHint = false))
    public CallToolResult runInSession(
            @McpToolParam(description = "The sessionId that start_session answered with") String sessionId,
            @McpToolParam(description = "One of the languages start_session answered with, such as python, "
                    + "or shell for shell commands")
                    String language,
            @McpToolParam(description = "The program or shell commands to run") String code,
            @McpToolParam(required = false, description = "Text for the program to read from its standard input")
                    String stdin,
            @McpToolParam(required = false, description = "How many seconds the run may take. "
                    + "The server default if left out")
                    Integer timeoutSec) {
        SessionExecRequest request = new SessionExecRequest(language, code, stdin, timeoutSec);
        return results.answer(() -> sessionService.exec(
                Caller.current(), ToolResults.uuid("sessionId", sessionId), results.validated(request)));
    }

    /** The hints: it removes the session's files, and ending a session twice changes nothing more. */
    @McpTool(
            name = "end_session",
            description = """
                    Ends a session and removes its sandbox, with its files. A session that has already \
                    ended stays as it is, and the answer says why it ended.""",
            annotations = @McpAnnotations(
                    title = "End a session",
                    readOnlyHint = false,
                    destructiveHint = true,
                    idempotentHint = true,
                    openWorldHint = false))
    public CallToolResult endSession(
            @McpToolParam(description = "The sessionId that start_session answered with") String sessionId) {
        return results.answer(() -> {
            Caller caller = Caller.current();
            UUID id = ToolResults.uuid("sessionId", sessionId);
            sessionService.delete(caller, id);
            return resultOf(sessionService.get(caller, id));
        });
    }

    /** The hints: it only reads, and the same call gives the same answer while nothing changes. */
    @McpTool(
            name = "list_sessions",
            description = "Lists this account's sessions, newest first and " + ToolResults.PAGE_SIZE + " to a page, "
                    + "each as start_session answers. Agents with keys of the same account share their sessions: "
                    + "createdBy names the key one was started with, and you can go on in one that another agent "
                    + "started. That agent may still be using it, so end a session you did not start only when "
                    + "asked to.",
            annotations = @McpAnnotations(
                    title = "List sessions",
                    readOnlyHint = true,
                    destructiveHint = false,
                    idempotentHint = true,
                    openWorldHint = false))
    public CallToolResult listSessions(
            @McpToolParam(required = false, description = "Only sessions with this status. ACTIVE if left out: "
                    + "the ones that run_in_session takes")
                    SessionStatus status,
            @McpToolParam(required = false, description = "Which page, counted from 0. The first if left out")
                    Integer page) {
        SessionStatus wanted = status == null ? SessionStatus.ACTIVE : status;
        return results.answer(() -> SessionListResult.of(
                sessionService.list(Caller.current(), wanted, ToolResults.page(page), ToolResults.PAGE_SIZE)
                        .map(this::resultOf)));
    }

    /** The hints: as for list_sessions. */
    @McpTool(
            name = "list_files",
            description = """
                    Lists the files and folders in a session's /workspace: the path of each, \
                    relative to /workspace, its type, its size in bytes and when it last changed. At \
                    most 1000, with truncated set when there are more.""",
            annotations = @McpAnnotations(
                    title = "List a session's files",
                    readOnlyHint = true,
                    destructiveHint = false,
                    idempotentHint = true,
                    openWorldHint = false))
    public CallToolResult listFiles(
            @McpToolParam(description = "The sessionId that start_session answered with") String sessionId) {
        return results.answer(
                () -> sessionService.listFiles(Caller.current(), ToolResults.uuid("sessionId", sessionId)));
    }

    /** The hints: as for list_sessions. */
    @McpTool(
            name = "get_file",
            description = "Shows one file from a session's /workspace. A PNG, JPEG, GIF or WebP image of up to "
                    + MAX_IMAGE_MB + " MB comes back as an image to look at, and a UTF-8 text file of up to "
                    + MAX_TEXT_KB + " KB as its text. Any other file comes back as the command that downloads it.",
            annotations = @McpAnnotations(
                    title = "Show a file of a session",
                    readOnlyHint = true,
                    destructiveHint = false,
                    idempotentHint = true,
                    openWorldHint = false))
    public CallToolResult getFile(
            @McpToolParam(description = "The sessionId that start_session answered with") String sessionId,
            @McpToolParam(description = "The file's path, relative to /workspace, such as plots/sales.png")
                    String path) {
        return results.contents(() -> {
            Caller caller = Caller.current();
            UUID id = ToolResults.uuid("sessionId", sessionId);
            String file = WorkspacePaths.normalize(path);
            Download download = sessionService.download(caller, id, file, SessionTools::read);
            if (download.content() != null) {
                String imageType = imageType(download.content());
                if (imageType != null) {
                    return List.of(ImageContent.builder(Base64.getEncoder().encodeToString(download.content()), imageType).build());
                }
                String text = text(download.content());
                if (text != null) {
                    return List.of(TextContent.builder(text).build());
                }
            }
            return link(sessionService.get(caller, id), file, download.size());
        });
    }

    private SessionResult resultOf(Session session) {
        SessionProperties.Environment environment = properties.environments().get(session.getEnvironment());
        Set<String> languages = environment == null ? Set.of() : environment.languages();
        return SessionResult.of(session, new TreeSet<>(languages), filesUrl(session.getId()));
    }

    /** A file too large to show is not read: the connection to the worker is ended, and the rest is not sent. */
    private static Download read(long size, InputStream content) throws IOException {
        if (size > MAX_IMAGE_BYTES) {
            return new Download(size, null);
        }
        byte[] bytes = content.readNBytes(MAX_IMAGE_BYTES + 1);
        return bytes.length > MAX_IMAGE_BYTES ? new Download(size, null) : new Download(bytes.length, bytes);
    }

    /** From the file's first bytes, not its name, so it always matches what the model gets. */
    private static String imageType(byte[] content) {
        for (Map.Entry<String, byte[]> signature : IMAGE_SIGNATURES.entrySet()) {
            if (Arrays.equals(content, 0, Math.min(content.length, signature.getValue().length),
                    signature.getValue(), 0, signature.getValue().length)) {
                return signature.getKey();
            }
        }
        boolean webp = content.length >= 12
                && new String(content, 0, 4, StandardCharsets.ISO_8859_1).equals("RIFF")
                && new String(content, 8, 4, StandardCharsets.ISO_8859_1).equals("WEBP");
        return webp ? "image/webp" : null;
    }

    /** Null if too large or not UTF-8. */
    private static String text(byte[] content) {
        if (content.length > MAX_TEXT_BYTES) {
            return null;
        }
        for (byte b : content) {
            // UTF-8 text never has it, and most binary files do.
            if (b == 0) {
                return null;
            }
        }
        try {
            // A new decoder reports a malformed byte instead of replacing it.
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException notUtf8) {
            return null;
        }
    }

    /** The code in the session chose the file's name, so it is quoted for the shell in the curl command. */
    private static List<Content> link(Session session, String file, long size) {
        String url = filesUrl(session.getId()) + "/" + WorkspacePaths.inUrl(file);
        String name = file.substring(file.lastIndexOf('/') + 1);
        String type = MediaTypeFactory.getMediaType(name).orElse(MediaType.APPLICATION_OCTET_STREAM).toString();
        String text = file + " is " + size + " bytes of " + type + ", which get_file does not show. Download it with: "
                + "curl -H 'Authorization: Bearer " + session.getFilesKey() + "' -o " + shellQuoted(name) + " "
                + shellQuoted(url);
        ResourceLink link = ResourceLink.builder().name(name).uri(url).mimeType(type).size(size).build();
        return List.of(TextContent.builder(text).build(), link);
    }

    /**
     * On the host and port the agent called this API on. Tool calls run on the thread of their HTTP
     * request, so that request is at hand.
     */
    private static String filesUrl(UUID id) {
        return ServletUriComponentsBuilder.fromCurrentContextPath()
                .path("/api/v1/sessions/{id}/files")
                .buildAndExpand(id)
                .toUriString();
    }

    /** In single quotes, which the shell takes literally, apart from a single quote itself. */
    private static String shellQuoted(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /** @param content null if the file is too large to show */
    private record Download(long size, byte[] content) {
    }
}
