package io.gommage.api.website;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Component;

/** Spring Security runs this when GitHub has sent someone back. It asks GitHub who that is. */
@Component
class GitHubSignIn implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

    static final String NOT_LISTED = "not_listed";

    private static final Logger log = LoggerFactory.getLogger(GitHubSignIn.class);

    private final DefaultOAuth2UserService github = new DefaultOAuth2UserService();
    private final SignUpProperties properties;
    private final SignUp signUp;

    GitHubSignIn(SignUpProperties properties, SignUp signUp) {
        this.properties = properties;
        this.signUp = signUp;
    }

    @Override
    public OAuth2User loadUser(OAuth2UserRequest request) {
        OAuth2User person = github.loadUser(request);
        long id = person.<Number>getAttribute("id").longValue();
        String name = person.getAttribute("login");
        if (!properties.lets(name)) {
            log.info("{} from GitHub was not let in: not in gommage.sign-up.github-names", name);
            throw new OAuth2AuthenticationException(NOT_LISTED);
        }
        try {
            return signUp.visitor(id, name);
        } catch (DataIntegrityViolationException e) {
            // Two first sign-ins at the same moment. The other one has made the account.
            return signUp.visitor(id, name);
        }
    }
}
