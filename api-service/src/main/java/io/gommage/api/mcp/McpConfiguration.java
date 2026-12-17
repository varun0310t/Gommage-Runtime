package io.gommage.api.mcp;

import io.gommage.api.session.SessionProperties;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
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

    /** Where the environments go, one to a line. */
    static final String ENVIRONMENTS = "{environments}";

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
     * The sizes and environments are lists, which ${...} in the settings cannot write out, so they
     * are filled in here. The starter has already set the instructions from the settings when it
     * runs this.
     */
    @Bean
    McpStatelessSyncServerCustomizer instructionsWithSessions(McpServerProperties server, SessionProperties sessions) {
        String instructions = server.getInstructions()
                .replace(SIZES, describeSizes(sessions.sizes()))
                .replace(ENVIRONMENTS, describeEnvironments(sessions.environments()));
        return specification -> specification.instructions(instructions);
    }

    /** Such as "small (0.5 CPU, 512 MB of memory, 256 MB of /workspace, 64 processes)" for each. */
    static String describeSizes(Map<String, SessionProperties.Size> sizes) {
        return sizes.entrySet().stream()
                .map(entry -> entry.getKey() + " (" + cpus(entry.getValue().cpuMillicores()) + " CPU, "
                        + entry.getValue().memoryMb() + " MB of memory, "
                        + entry.getValue().workspaceMb() + " MB of /workspace, "
                        + entry.getValue().processes() + " processes)")
                .collect(Collectors.joining(", "));
    }

    /**
     * One line for each, with its languages and what it may reach, such as
     * "python-pip (python, shell): only pypi.org and files.pythonhosted.org".
     */
    static String describeEnvironments(Map<String, SessionProperties.Environment> environments) {
        return environments.entrySet().stream()
                .map(entry -> entry.getKey() + " (" + String.join(", ", new TreeSet<>(entry.getValue().languages()))
                        + "): " + reach(entry.getValue()))
                .collect(Collectors.joining("\n"));
    }

    private static String reach(SessionProperties.Environment environment) {
        return switch (environment.network()) {
            case OFF -> "no network";
            case ALLOWLIST -> "only " + inWords(environment.allowedHosts());
            case PUBLIC -> "any public host";
        };
    }

    /** "a", "a and b", "a, b and c". */
    private static String inWords(List<String> items) {
        if (items.size() == 1) {
            return items.getFirst();
        }
        return String.join(", ", items.subList(0, items.size() - 1)) + " and " + items.getLast();
    }

    /** 500 is "0.5" and 2000 is "2". */
    private static String cpus(int millicores) {
        return BigDecimal.valueOf(millicores, 3).stripTrailingZeros().toPlainString();
    }
}
