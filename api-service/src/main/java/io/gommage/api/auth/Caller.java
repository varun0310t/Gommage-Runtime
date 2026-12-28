package io.gommage.api.auth;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;

/**
 * Who sent a request: an account, by one of its keys. Spring Security keeps it for as long as the
 * request runs. The methods are the ones it asks of anyone it lets in.
 *
 * @param keyName the name of the API key. For a files key, of the one its session was started with
 * @param opens what the key opens in the account: {@link #EVERYTHING} or {@link #filesOf}
 */
public record Caller(UUID accountId, String keyName, String opens) implements OAuth2AuthenticatedPrincipal {

    static final String EVERYTHING = "everything";

    /** With an API key. */
    public Caller(UUID accountId, String keyName) {
        this(accountId, keyName, EVERYTHING);
    }

    static String filesOf(String sessionId) {
        return "files of session " + sessionId;
    }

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

    /** The rules in AuthConfiguration go by it. */
    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority(opens));
    }
}
