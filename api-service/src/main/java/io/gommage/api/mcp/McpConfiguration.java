package io.gommage.api.mcp;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * What the MCP endpoint needs beyond the Spring AI starter, which sets up the endpoint itself from
 * the spring.ai.mcp.server settings.
 */
@Configuration(proxyBeanMethods = false)
class McpConfiguration {

    /** The Origin check, on the MCP endpoint only. The REST API is not affected. */
    @Bean
    FilterRegistrationBean<OriginCheckFilter> mcpOriginCheck(
            McpProperties properties, @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) {
        FilterRegistrationBean<OriginCheckFilter> registration =
                new FilterRegistrationBean<>(new OriginCheckFilter(properties.allowedOrigins()));
        registration.addUrlPatterns(endpoint, endpoint + "/*");
        return registration;
    }
}
