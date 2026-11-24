package io.gommage.api.mcp;

import io.gommage.api.session.CreateSessionRequest;
import io.gommage.api.session.SessionExecRequest;
import io.gommage.api.session.SessionProperties;
import io.gommage.api.session.SessionService;
import io.gommage.jobstore.Session;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpTool.McpAnnotations;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

/**
 * The tools for sessions: sandboxes that keep running between runs, so the files one run writes in
 * /workspace are there for the next. start_session, run_in_session and end_session do what POST
 * /api/v1/sessions, POST /api/v1/sessions/{id}/exec and DELETE /api/v1/sessions/{id} do, through
 * the same SessionService. They are found and offered the way {@link JobTools} describes.
 */
@Component
public class SessionTools {

    /** The environment of a session that asks for none. The REST API has no default: it needs one. */
    private static final String DEFAULT_ENVIRONMENT = "python";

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
                    sessionId, the languages run_in_session takes in it, and its limits. Call \
                    end_session when done with it.""",
            annotations = @McpAnnotations(
                    title = "Start a session",
                    readOnlyHint = false,
                    destructiveHint = false,
                    idempotentHint = false,
                    openWorldHint = false))
    public CallToolResult startSession(
            @McpToolParam(required = false, description = "What the session runs, such as python. "
                    + "python if left out")
                    String environment,
            @McpToolParam(required = false, description = "How much CPU the session may use, in thousandths "
                    + "of a core: 500 is half a core. The server default if left out")
                    Integer cpuMillicores,
            @McpToolParam(required = false, description = "How many MB of memory the session may use. Its "
                    + "files in /workspace count too. The server default if left out")
                    Integer memoryMb,
            @McpToolParam(required = false, description = "How many seconds the session may go without a run "
                    + "before it ends. The server default if left out")
                    Integer idleTimeoutSec,
            @McpToolParam(required = false, description = "How many seconds after it starts the session ends "
                    + "at the latest. The server default if left out")
                    Integer maxLifetimeSec) {
        CreateSessionRequest request = new CreateSessionRequest(
                environment == null ? DEFAULT_ENVIRONMENT : environment,
                new CreateSessionRequest.Limits(cpuMillicores, memoryMb, idleTimeoutSec, maxLifetimeSec));
        return results.answer(() -> resultOf(sessionService.create(results.validated(request))));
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
        return results.answer(
                () -> sessionService.exec(ToolResults.uuid("sessionId", sessionId), results.validated(request)));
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
            UUID id = ToolResults.uuid("sessionId", sessionId);
            sessionService.delete(id);
            return resultOf(sessionService.get(id));
        });
    }

    private SessionResult resultOf(Session session) {
        Set<String> languages = properties.environments().getOrDefault(session.getEnvironment(), Set.of());
        return SessionResult.of(session, new TreeSet<>(languages));
    }
}
