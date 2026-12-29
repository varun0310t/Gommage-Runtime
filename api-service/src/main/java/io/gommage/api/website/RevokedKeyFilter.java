package io.gommage.api.website;

import io.gommage.api.auth.ApiKeys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.filter.OncePerRequestFilter;

/** Revoking a key stops it at once on the API. This does the same for a browser that signed in with it. */
class RevokedKeyFilter extends OncePerRequestFilter {

    private final ApiKeys keys;

    RevokedKeyFilter(ApiKeys keys) {
        this.keys = keys;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Optional<Visitor> visitor = Visitor.signedIn().filter(signedIn -> signedIn.keyName() != null);
        if (visitor.isPresent() && !keys.works(visitor.get().accountId(), visitor.get().keyName())) {
            new SecurityContextLogoutHandler()
                    .logout(request, response, SecurityContextHolder.getContext().getAuthentication());
        }
        chain.doFilter(request, response);
    }
}
