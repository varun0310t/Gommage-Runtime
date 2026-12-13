package io.gommage.api.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.gommage.api.job.InvalidJobException;
import io.gommage.api.job.JobNotFoundException;
import io.gommage.api.messaging.QueueUnavailableException;
import io.gommage.api.session.InvalidSessionException;
import io.gommage.api.session.NoWorkerAvailableException;
import io.gommage.api.session.SessionBusyException;
import io.gommage.api.session.SessionEndedException;
import io.gommage.api.session.SessionFileNotFoundException;
import io.gommage.api.session.SessionNotFoundException;
import io.gommage.api.session.SessionStartingException;
import io.gommage.common.session.InvalidWorkspacePathException;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Content;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds what the tools answer with: JSON text, for the agent to read. Null fields are left out, to
 * keep the answer short: a job that has not ended has no exitCode, for one.
 *
 * <p>When a call goes wrong in a way the agent can fix, such as an unknown language or a session
 * that has ended, the answer is a tool error with the same message the REST API gives. Any other
 * exception is logged, and the agent gets a plain message only, because exception messages can name
 * hosts, ports and SQL. The MCP library would pass those messages on as they are, and would not log
 * them.
 */
@Component
class ToolResults {

    private static final Logger log = LoggerFactory.getLogger(ToolResults.class);

    private final JsonMapper json;
    private final Validator validator;

    ToolResults(JsonMapper json, Validator validator) {
        // A copy of the application's mapper, so values are written as everywhere else, apart from
        // the null fields.
        this.json = json.rebuild()
                .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
                .build();
        this.validator = validator;
    }

    /** Does a tool's work and answers with what it returns, as JSON, or with a tool error. */
    CallToolResult answer(Supplier<?> work) {
        return contents(() -> List.of(TextContent.builder(json.writeValueAsString(work.get())).build()));
    }

    /** Does a tool's work and answers with the contents it returns, or with a tool error. */
    CallToolResult contents(Supplier<List<Content>> work) {
        try {
            return CallToolResult.builder().isError(false).content(work.get()).build();
        } catch (InvalidArgumentsException | InvalidJobException | JobNotFoundException | InvalidSessionException
                | SessionNotFoundException | SessionStartingException | SessionBusyException
                | NoWorkerAvailableException | InvalidWorkspacePathException | SessionFileNotFoundException e) {
            // Their messages are written for clients. A NoWorkerAvailableException keeps the
            // worker's address in its cause, which is not sent.
            return error(e.getMessage());
        } catch (SessionEndedException e) {
            // The session's files went with it, so the agent has to start over in a new one.
            return error(e.getMessage() + ". Its files are gone. Start a new session with start_session.");
        } catch (QueueUnavailableException e) {
            log.error("The job queue is unavailable", e);
            return error("The job queue is unavailable. Try again shortly.");
        } catch (RuntimeException e) {
            log.error("An MCP tool call failed", e);
            return error("Something went wrong on the server. Try again later.");
        }
    }

    /**
     * Checks a request against the rules on its fields, such as @NotBlank and @Positive. The REST
     * API checks the same rules with @Valid. The services leave them out and only check what the
     * rules cannot, such as the maximum limits. The MCP library's own check, against the tool's
     * input schema, lets a blank code or a timeoutSec of 0 through. So a tool checks them here.
     *
     * @return the request, when it keeps every rule
     * @throws InvalidArgumentsException naming each field that breaks a rule
     */
    <T> T validated(T request) {
        Set<ConstraintViolation<T>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            throw new InvalidArgumentsException(violations.stream()
                    .map(violation -> violation.getPropertyPath() + " " + violation.getMessage())
                    .sorted()
                    .collect(Collectors.joining("; ")));
        }
        return request;
    }

    /**
     * Reads an id that the agent passed as text.
     *
     * @param name the argument's name, for the error message
     * @throws InvalidArgumentsException if the value is not a UUID
     */
    static UUID uuid(String name, String value) {
        try {
            return UUID.fromString(value == null ? "" : value.strip());
        } catch (IllegalArgumentException e) {
            throw new InvalidArgumentsException(name + " must be a UUID");
        }
    }

    private static CallToolResult error(String message) {
        return CallToolResult.builder().isError(true).addTextContent(message).build();
    }
}
