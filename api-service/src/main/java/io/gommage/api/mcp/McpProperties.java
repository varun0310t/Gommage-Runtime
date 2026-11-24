package io.gommage.api.mcp;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The gommage.mcp settings in application.yaml. The MCP server itself is set up under
 * spring.ai.mcp.server.
 *
 * @param allowedOrigins the web origins, such as http://localhost:6274, whose browser requests
 *     may reach the MCP endpoint. A request without an Origin header always may.
 */
@ConfigurationProperties("gommage.mcp")
public record McpProperties(Set<String> allowedOrigins) {

    public McpProperties {
        allowedOrigins = allowedOrigins == null ? Set.of() : Set.copyOf(allowedOrigins);
    }
}
