package io.gommage.api.mcp;

import io.gommage.api.job.InvalidJobException;
import io.gommage.api.job.JobNotFoundException;
import io.gommage.api.messaging.QueueUnavailableException;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds what the tools answer with: JSON text, for the agent to read.
 *
 * <p>When a call goes wrong in a way the agent can fix, such as an unknown language or a job id
 * that does not exist, the answer is a tool error with the same message the REST API gives. Any
 * other exception is logged, and the agent gets a plain message only, because exception messages
 * can name hosts, ports and SQL. The MCP library would pass those messages on as they are, and
 * would not log them.
 */
@Component
class ToolResults {

    private static final Logger log = LoggerFactory.getLogger(ToolResults.class);

    private final JsonMapper json;
    private final Validator validator;

    ToolResults(JsonMapper json, Validator validator) {
        this.json = json;
        this.validator = validator;
    }

    /** Does a tool's work and answers with what it returns, as JSON, or with a tool error. */
    CallToolResult answer(Supplier<?> work) {
        try {
            return CallToolResult.builder()
                    .isError(false)
                    .addTextContent(json.writeValueAsString(work.get()))
                    .build();
        } catch (InvalidArgumentsException | InvalidJobException | JobNotFoundException e) {
            return error(e.getMessage());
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
