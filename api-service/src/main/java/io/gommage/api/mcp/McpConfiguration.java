package io.gommage.api.mcp;

import io.gommage.api.session.SessionProperties;
import java.math.BigDecimal;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.ai.mcp.customizer.McpStatelessSyncServerCustomizer;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The starter sets up the endpoint itself, from the spring.ai.mcp.server settings. */
@Configuration(proxyBeanMethods = false)
class McpConfiguration {

    /** Where the sizes go in spring.ai.mcp.server.instructions. */
    static final String SIZES = "{sizes}";

    /** On the MCP endpoint only. */
    @Bean
    FilterRegistrationBean<OriginCheckFilter> mcpOriginCheck(
            McpProperties properties, @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) {
        FilterRegistrationBean<OriginCheckFilter> registration =
                new FilterRegistrationBean<>(new OriginCheckFilter(properties.allowedOrigins()));
        registration.addUrlPatterns(endpoint, endpoint + "/*");
        return registration;
    }

    /**
     * The sizes are a list, which ${...} in the settings cannot write out, so they are filled in
     * here. The starter has already set the instructions from the settings when it runs this.
     */
    @Bean
    McpStatelessSyncServerCustomizer instructionsWithSizes(McpServerProperties server, SessionProperties sessions) {
        String instructions = server.getInstructions().replace(SIZES, describe(sessions.sizes()));
        return specification -> specification.instructions(instructions);
    }

    /** Such as "small (0.5 CPU, 512 MB of memory, 256 MB of /workspace, 64 processes)" for each. */
    static String describe(Map<String, SessionProperties.Size> sizes) {
        return sizes.entrySet().stream()
                .map(entry -> entry.getKey() + " (" + cpus(entry.getValue().cpuMillicores()) + " CPU, "
                        + entry.getValue().memoryMb() + " MB of memory, "
                        + entry.getValue().workspaceMb() + " MB of /workspace, "
                        + entry.getValue().processes() + " processes)")
                .collect(Collectors.joining(", "));
    }

    /** 500 is "0.5" and 2000 is "2". */
    private static String cpus(int millicores) {
        return BigDecimal.valueOf(millicores, 3).stripTrailingZeros().toPlainString();
    }
}
