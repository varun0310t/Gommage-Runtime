package io.gommage.api.auth;

import java.util.Optional;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OAuth2IntrospectionException;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import org.springframework.stereotype.Component;

/** Spring Security reads the key from the Authorization header, and asks this whose it is. */
@Component
class ApiKeyIntrospector implements OpaqueTokenIntrospector {

    private final ApiKeys keys;

    ApiKeyIntrospector(ApiKeys keys) {
        this.keys = keys;
    }

    /**
     * @throws BadOpaqueTokenException if the key does not work
     * @throws OAuth2IntrospectionException if that could not be found out, such as with the database down
     */
    @Override
    public Caller introspect(String key) {
        Optional<Caller> caller;
        try {
            caller = keys.callerOf(key);
        } catch (RuntimeException e) {
            throw new OAuth2IntrospectionException("The key could not be looked up", e);
        }
        return caller.orElseThrow(() -> new BadOpaqueTokenException("There is no such key, or it was revoked"));
    }
}
