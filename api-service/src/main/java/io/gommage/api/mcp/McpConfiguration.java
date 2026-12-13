package io.gommage.api.mcp;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The starter sets up the endpoint itself, from the spring.ai.mcp.server settings. */
@Configuration(proxyBeanMethods = false)
class McpConfiguration {

    /** On the MCP endpoint only. */
    @Bean
    FilterRegistrationBean<OriginCheckFilter> mcpOriginCheck(
            McpProperties properties, @Value("${spring.ai.mcp.server.streamable-http.mcp-endpoint:/mcp}") String endpoint) {
        FilterRegistrationBean<OriginCheckFilter> registration =
                new FilterRegistrationBean<>(new OriginCheckFilter(properties.allowedOrigins()));
        registration.addUrlPatterns(endpoint, endpoint + "/*");
        return registration;
    }
}
