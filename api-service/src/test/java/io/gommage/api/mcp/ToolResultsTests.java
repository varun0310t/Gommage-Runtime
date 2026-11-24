package io.gommage.api.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.gommage.api.messaging.QueueUnavailableException;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the agent gets when a tool call fails because something on the server is broken. That
 * cannot be brought about through the real tools in a test, so the exceptions here are made up,
 * with messages that name internals the agent must not see.
 */
@ExtendWith(OutputCaptureExtension.class)
class ToolResultsTests {

    private final ToolResults results =
            new ToolResults(JsonMapper.builder().build(), Validation.buildDefaultValidatorFactory().getValidator());

    @Test
    void anUnexpectedExceptionIsLoggedAndTheAgentGetsAPlainMessage(CapturedOutput log) {
        CallToolResult result = results.answer(() -> {
            throw new IllegalStateException("Connection to db.internal:5432 refused");
        });

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("Something went wrong on the server. Try again later.");
        assertThat(log).contains("Connection to db.internal:5432 refused");
    }

    @Test
    void aJobQueueThatIsDownIsLoggedAndTheAgentGetsAPlainMessage(CapturedOutput log) {
        CallToolResult result = results.answer(() -> {
            throw new QueueUnavailableException("Could not reach kafka.internal:9092", new RuntimeException());
        });

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).isEqualTo("The job queue is unavailable. Try again shortly.");
        assertThat(log).contains("Could not reach kafka.internal:9092");
    }

    private static String text(CallToolResult result) {
        return ((TextContent) result.content().get(0)).text();
    }
}
