package io.gommage.api.website;

import io.gommage.api.auth.Caller;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.user.OAuth2User;

/**
 * Who is signed in to the website, kept by the server for as long as their browser's session lasts.
 * Not a {@link Caller}, because nobody can use the API with this.
 *
 * @param keyName the API key they signed in with. Null for a person who came from GitHub
 */
public record Visitor(UUID accountId, String accountName, String keyName) implements OAuth2User {

    static final String MANAGE_KEYS = "manage keys";

    /** Empty when nobody is signed in. */
    static Optional<Visitor> signedIn() {
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        return who != null && who.getPrincipal() instanceof Visitor visitor ? Optional.of(visitor) : Optional.empty();
    }

    /** For what needs a sign-in. */
    static Visitor current() {
        return signedIn().orElseThrow();
    }

    /** For the services, which show each account only what is its own. */
    Caller asCaller() {
        return new Caller(accountId, keyName);
    }

    /** Only a person does. Otherwise a leaked key could be used to make more of them. */
    public boolean managesKeys() {
        return keyName == null;
    }

    @Override
    public String getName() {
        return accountName;
    }

    @Override
    public Map<String, Object> getAttributes() {
        return Map.of();
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return managesKeys() ? List.of(new SimpleGrantedAuthority(MANAGE_KEYS)) : List.of();
    }
}
