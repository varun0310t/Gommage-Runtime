package io.gommage.api.website;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.StringUtils;

/**
 * @param open whether everyone on GitHub may sign in, and gets an account. If not, only githubNames
 */
@ConfigurationProperties("gommage.sign-up")
public record SignUpProperties(
        @DefaultValue("false") boolean open, @DefaultValue Set<String> githubNames, @DefaultValue GitHub github) {

    /** GitHub takes Octocat and octocat for the same name. */
    boolean lets(String githubName) {
        return open || githubNames.stream().anyMatch(githubName::equalsIgnoreCase);
    }

    /**
     * An app registered there, whose id and secret show GitHub who is asking.
     *
     * @param url another one than github.com only for GitHub Enterprise, as for apiUrl
     */
    public record GitHub(
            @DefaultValue("") String clientId,
            @DefaultValue("") String clientSecret,
            @DefaultValue("https://github.com") String url,
            @DefaultValue("https://api.github.com") String apiUrl) {

        public GitHub {
            if (StringUtils.hasText(clientId) != StringUtils.hasText(clientSecret)) {
                throw new IllegalArgumentException("Signing in with GitHub needs both gommage.sign-up.github.client-id"
                        + " and gommage.sign-up.github.client-secret, and only one of them is set");
            }
        }

        boolean isSetUp() {
            return StringUtils.hasText(clientId);
        }
    }
}
