package io.gommage.api.website;

import io.gommage.api.auth.ApiKeys;
import io.gommage.jobstore.AccountRepository;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.HttpSessionOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.HttpStatusAccessDeniedHandler;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.savedrequest.NullRequestCache;

/**
 * The website's door, for people: they sign in once, and a cookie says it is them. The API's door,
 * in AuthConfiguration, is for programs and takes only keys. So another site that is open in the
 * same browser cannot run code with someone's sign-in.
 */
@Configuration(proxyBeanMethods = false)
class WebsiteConfiguration {

    private static final Logger log = LoggerFactory.getLogger(WebsiteConfiguration.class);

    /** The pages and what they are made of. They are the same for everyone, and show nothing by themselves. */
    private static final String[] PAGES = {"/", "/sign-in", "/jobs/*", "/keys", "/assets/**", "/icon.svg"};

    /** What the pages ask for, and signing in. Every other path is the API's, and needs a key. */
    private static final String[] ANSWERS = {"/website/**", "/oauth2/**", "/login/oauth2/**"};

    /** Only our own script may run, and not one that comes in with a job's output. */
    private static final String ONLY_OUR_OWN = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; "
            + "connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'";

    /** The pages run in the browser and ask with scripts, so most answers are a status and no redirect. */
    @Bean
    @Order(1)
    SecurityFilterChain theWebsiteNeedsASignIn(
            HttpSecurity http,
            SignUpProperties signUp,
            GitHubSignIn gitHubSignIn,
            ApiKeys keys,
            AccountRepository accounts) {
        // The pages read this cookie and send it back in a header. Those of another site cannot read it.
        CookieCsrfTokenRepository csrfTokens = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfTokens.setCookieName("gommage-csrf");

        http.securityMatchers(paths -> paths.requestMatchers(PAGES).requestMatchers(ANSWERS))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(PAGES)
                        .permitAll()
                        .requestMatchers("/website/visitor")
                        .permitAll()
                        .requestMatchers("/website/keys/**")
                        .hasAuthority(Visitor.MANAGE_KEYS)
                        .anyRequest()
                        .authenticated())
                .csrf(csrf -> csrf.spa().csrfTokenRepository(csrfTokens))
                .headers(headers -> headers.contentSecurityPolicy(policy -> policy.policyDirectives(ONLY_OUR_OWN)))
                // Or a sign-in would lead to what was refused last, which is JSON and no page.
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED))
                        .accessDeniedHandler(new HttpStatusAccessDeniedHandler(HttpStatus.FORBIDDEN)))
                .authenticationProvider(new KeySignIn(keys, accounts))
                .formLogin(form -> form.loginProcessingUrl("/website/sign-in")
                        .passwordParameter("key")
                        .successHandler((request, response, who) -> response.setStatus(HttpStatus.NO_CONTENT.value()))
                        .failureHandler((request, response, e) -> response.setStatus(HttpStatus.UNAUTHORIZED.value())))
                .logout(logout -> logout.logoutUrl("/website/sign-out")
                        .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)))
                .addFilterBefore(new RevokedKeyFilter(keys), AuthorizationFilter.class);
        if (signUp.github().isSetUp()) {
            // The browser itself goes to GitHub and comes back, so this does redirect.
            http.oauth2Login(login -> login
                    .clientRegistrationRepository(new InMemoryClientRegistrationRepository(gitHub(signUp.github())))
                    // GitHub's token is only needed once. This way it goes when the session does.
                    .authorizedClientRepository(new HttpSessionOAuth2AuthorizedClientRepository())
                    .userInfoEndpoint(who -> who.userService(gitHubSignIn))
                    .failureHandler(WebsiteConfiguration::backToSignIn));
        }
        return http.build();
    }

    /** Without a scope, so it asks for no permission at all: who someone is on GitHub is public. */
    private static ClientRegistration gitHub(SignUpProperties.GitHub github) {
        return ClientRegistration.withRegistrationId("github")
                .clientId(github.clientId())
                .clientSecret(github.clientSecret())
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .authorizationUri(github.url() + "/login/oauth/authorize")
                .tokenUri(github.url() + "/login/oauth/access_token")
                .userInfoUri(github.apiUrl() + "/user")
                .userNameAttributeName("login")
                .build();
    }

    /** The sign-in page has a sentence for each of these. */
    private static void backToSignIn(
            HttpServletRequest request, HttpServletResponse response, AuthenticationException e) throws IOException {
        String gitHubSaid = e instanceof OAuth2AuthenticationException gitHub ? gitHub.getError().getErrorCode() : "";
        String problem;
        if (gitHubSaid.equals(GitHubSignIn.NOT_LISTED)) {
            problem = "not-listed";
        } else if (gitHubSaid.equals("access_denied")) {
            problem = "cancelled";
        } else {
            log.warn("A sign-in did not work", e);
            problem = "other";
        }
        response.sendRedirect(request.getContextPath() + "/sign-in?problem=" + problem);
    }

    @Bean
    ApplicationRunner sayWhenNobodyMaySignIn(SignUpProperties signUp) {
        return args -> {
            if (signUp.github().isSetUp() && !signUp.open() && signUp.githubNames().isEmpty()) {
                log.warn("Signing in with GitHub is set up, but nobody may use it. Put names in "
                        + "gommage.sign-up.github-names, or let everyone in with gommage.sign-up.open=true");
            }
        };
    }
}
