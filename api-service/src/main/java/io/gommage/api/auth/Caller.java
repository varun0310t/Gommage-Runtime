package io.gommage.api.auth;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;

/**
 * Who sent a request: an account, by one of its keys. Spring Security keeps it for as long as the
 * request runs. The methods are the ones it asks of anyone it lets in.
 */
public record Caller(UUID accountId, String keyName) implements OAuth2AuthenticatedPrincipal {

    /**
     * Of the request this thread is working on. Endpoints and tools do not take it as a parameter:
     * Spring would fill it in from the URL, and the MCP library would ask the model for it.
     */
    public static Caller current() {
        return (Caller) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }

    @Override
    public String getName() {
        return keyName;
    }

    @Override
    public Map<String, Object> getAttributes() {
        return Map.of();
    }

    /** None: every key may do everything in its own account. */
    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of();
    }
}
