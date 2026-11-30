package io.gommage.api.mcp;

import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The gommage.mcp settings in application.yaml. The MCP server itself is set up under
 * spring.ai.mcp.server.
 *
 * @param maxWait how long run_code waits for its job to end. A job that has not ended by then comes
 *     back with its id and status so far, and the agent calls get_job for the result.
 * @param pollEvery how often run_code reads the job's row while it waits
 * @param allowedOrigins the web origins, such as http://localhost:6274, whose browser requests
 *     may reach the MCP endpoint. A request without an Origin header always may.
 */
@ConfigurationProperties("gommage.mcp")
public record McpProperties(Duration maxWait, Duration pollEvery, Set<String> allowedOrigins) {

    public McpProperties {
        allowedOrigins = allowedOrigins == null ? Set.of() : Set.copyOf(allowedOrigins);
    }
}
