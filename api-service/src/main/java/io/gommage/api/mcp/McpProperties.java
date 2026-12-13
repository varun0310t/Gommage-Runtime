package io.gommage.api.mcp;

import java.time.Duration;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param maxWait after this, run_code answers with the job so far, and the agent calls get_job
 * @param allowedOrigins a request without an Origin header always gets through
 */
@ConfigurationProperties("gommage.mcp")
public record McpProperties(Duration maxWait, Duration pollEvery, Set<String> allowedOrigins) {

    public McpProperties {
        allowedOrigins = allowedOrigins == null ? Set.of() : Set.copyOf(allowedOrigins);
    }
}
