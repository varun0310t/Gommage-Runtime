package io.gommage.api.website;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;
import org.junit.jupiter.api.Test;

class SignUpPropertiesTests {

    @Test
    void onlyThoseOnTheListMaySignInUnlessItIsOpen() {
        SignUpProperties closed = signUp(false, Set.of("Octocat"), "", "");

        assertThat(closed.lets("octocat")).isTrue();
        assertThat(closed.lets("octocat-2")).isFalse();
        assertThat(signUp(false, Set.of(), "", "").lets("octocat")).isFalse();
        assertThat(signUp(true, Set.of(), "", "").lets("anyone")).isTrue();
    }

    @Test
    void halfOfWhatGitHubNeedsIsAMistake() {
        assertThat(signUp(false, Set.of(), "", "").github().isSetUp()).isFalse();
        assertThat(signUp(false, Set.of(), "id", "secret").github().isSetUp()).isTrue();
        assertThatThrownBy(() -> signUp(false, Set.of(), "id", ""))
                .hasMessageContaining("gommage.sign-up.github.client-secret");
    }

    private static SignUpProperties signUp(boolean open, Set<String> names, String clientId, String clientSecret) {
        return new SignUpProperties(open, names,
                new SignUpProperties.GitHub(clientId, clientSecret, "https://github.com", "https://api.github.com"));
    }
}
