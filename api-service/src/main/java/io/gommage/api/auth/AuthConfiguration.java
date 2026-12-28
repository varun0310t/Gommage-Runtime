package io.gommage.api.auth;

import jakarta.servlet.DispatcherType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.config.annotation.web.configurers.LogoutConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.OpaqueTokenAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.StrictHttpFirewall;

@Configuration(proxyBeanMethods = false)
class AuthConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AuthConfiguration.class);

    /** On every path, so a new endpoint is never open by mistake. */
    @Bean
    SecurityFilterChain everyRequestNeedsAKey(HttpSecurity http, KeyIntrospector keys, AuthProblems problems) {
        // Not http.oauth2ResourceServer(...), which uses the same filter: it would also announce an
        // OAuth login under /.well-known, and MCP clients would try to use it.
        BearerTokenAuthenticationFilter keyCheck =
                new BearerTokenAuthenticationFilter(new ProviderManager(new OpaqueTokenAuthenticationProvider(keys)));
        // For a header that holds no key at all, and for a key that does not work or could not be looked up.
        keyCheck.setAuthenticationEntryPoint(problems);
        keyCheck.setAuthenticationFailureHandler(problems::commence);
        return http.addFilter(keyCheck)
                .exceptionHandling(errors -> errors.authenticationEntryPoint(problems).accessDeniedHandler(problems))
                .authorizeHttpRequests(requests -> requests
                        // Not a request of its own: it writes the error of one that was turned away.
                        .dispatcherTypeMatchers(DispatcherType.ERROR)
                        .permitAll()
                        // All that a files key opens. The rest needs an API key, and so does every new endpoint.
                        .requestMatchers("/api/v1/sessions/{id}/files/**")
                        .access((caller, request) -> {
                            String itsFiles = Caller.filesOf(request.getVariables().get("id"));
                            return AuthorityAuthorizationManager.hasAnyAuthority(Caller.EVERYTHING, itsFiles)
                                    .authorize(caller, request);
                        })
                        .anyRequest()
                        .hasAuthority(Caller.EVERYTHING))
                // Nothing is remembered between requests. Each one brings its key.
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // CSRF works with what a browser sends by itself, such as a cookie, and never a key.
                .csrf(CsrfConfigurer::disable)
                // It would answer /logout, but nobody is logged in.
                .logout(LogoutConfigurer::disable)
                .build();
    }

    /**
     * Without its lists of forbidden characters, such as % and ; in a path: a file in a session may
     * be called 100%.txt or a;b.txt. The lists are for a server where a rule and an endpoint could
     * read one path in two ways. Here Spring's PathPattern reads it for both.
     */
    @Bean
    HttpFirewall firewallThatAllowsAnyFileName() {
        StrictHttpFirewall firewall = new StrictHttpFirewall();
        firewall.getEncodedUrlBlocklist().clear();
        firewall.getDecodedUrlBlocklist().clear();
        return firewall;
    }

    @Bean
    ApplicationRunner sayHowToMakeTheFirstKey(ApiKeys keys) {
        return args -> {
            if (!keys.any()) {
                log.warn("No API key works yet, so every request gets 401. To make one, run "
                        + "./gradlew -q :api-service:bootRun --args='create-key <account> <key name>'");
            }
        };
    }
}
