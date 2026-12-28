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
 * A mistake the agent can fix, such as an unknown language, is a tool error with the REST API's
 * message. Any other exception is logged, and the agent gets a plain message only: exception
 * messages can name hosts, ports and SQL, and the MCP library would pass them on as they are.
 */
@Component
class ToolResults {

    /** Of a list. Small, because the answer goes into the model's context. */
    static final int PAGE_SIZE = 20;

    /** As in the REST API's lists. */
    private static final int MAX_PAGE = 1_000_000;

    private static final Logger log = LoggerFactory.getLogger(ToolResults.class);

    private final JsonMapper json;
    private final Validator validator;

    ToolResults(JsonMapper json, Validator validator) {
        // A copy of the application's mapper, so values are written as everywhere else. Null
        // fields are left out, to keep the answers short.
        this.json = json.rebuild()
                .changeDefaultPropertyInclusion(inclusion -> inclusion.withValueInclusion(JsonInclude.Include.NON_NULL))
                .build();
        this.validator = validator;
    }

    /** Answers with what the work returns, as JSON. */
    CallToolResult answer(Supplier<?> work) {
        return contents(() -> List.of(TextContent.builder(json.writeValueAsString(work.get())).build()));
    }

    /** Answers with the contents the work returns, as they are. */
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
     * The rules on the request's fields, such as @NotBlank, which the REST API checks with @Valid.
     * The MCP library's own check, against the input schema, lets a blank code or a timeoutSec of 0
     * through.
     *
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

    /** @param name the argument's name, for the error message */
    static UUID uuid(String name, String value) {
        try {
            return UUID.fromString(value == null ? "" : value.strip());
        } catch (IllegalArgumentException e) {
            throw new InvalidArgumentsException(name + " must be a UUID");
        }
    }

    /** @param page the argument as the agent sent it. Null for the first page. */
    static int page(Integer page) {
        if (page == null) {
            return 0;
        }
        if (page < 0 || page > MAX_PAGE) {
            throw new InvalidArgumentsException("page must be from 0 to " + MAX_PAGE);
        }
        return page;
    }

    private static CallToolResult error(String message) {
        return CallToolResult.builder().isError(true).addTextContent(message).build();
    }
}
