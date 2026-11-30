package io.gommage.api.mcp;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Turns away requests to the MCP endpoint that come from a web page whose origin is not allowed.
 * The MCP spec requires this of HTTP servers: through DNS rebinding, a page open in the user's
 * browser could reach a server on localhost and run code through it.
 *
 * <p>A browser names the page's origin in the Origin header. Agents and other programs send none,
 * so they always get through.
 */
public class OriginCheckFilter extends OncePerRequestFilter {

    private final Set<String> allowedOrigins;

    public OriginCheckFilter(Set<String> allowedOrigins) {
        this.allowedOrigins = Set.copyOf(allowedOrigins);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin == null || allowedOrigins.contains(origin)) {
            chain.doFilter(request, response);
            return;
        }
        // As the spec suggests: a JSON-RPC error without an id, since the request is not read.
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(
                "{\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32600,\"message\":\"Requests from this origin are not allowed\"}}");
    }
}
