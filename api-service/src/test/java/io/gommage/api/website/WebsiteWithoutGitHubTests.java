package io.gommage.api.website;

import static org.assertj.core.api.Assertions.assertThat;

import io.gommage.api.TestKey;
import io.gommage.api.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.userdetails.UserDetailsService;

/** As it is when someone runs it for themselves and has set nothing. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "gommage.workers.lost-check-every=1h")
@Import(TestcontainersConfiguration.class)
class WebsiteWithoutGitHubTests {

    @LocalServerPort
    private int port;

    @Autowired
    private TestKey testKey;

    @Test
    void itTakesOnlyAKey() {
        Browser browser = new Browser(port);

        assertThat(browser.get("/website/visitor").body()).isEqualTo("{\"visitor\":null,\"gitHub\":false}");
        assertThat(browser.signInWithGitHub().status()).isEqualTo(401);
        assertThat(browser.signInWith(testKey.bearer().substring("Bearer ".length())).status()).isEqualTo(204);

        assertThat(browser.account()).isEqualTo(TestKey.ACCOUNT);
    }

    @Test
    void nobodyIsOnTheListAndItIsClosed(@Autowired SignUpProperties signUp) {
        assertThat(signUp.open()).isFalse();
        assertThat(signUp.githubNames()).isEmpty();
    }

    /** Spring Boot makes a user with a password of its own when it thinks that nobody else can sign in. */
    @Test
    void thereIsNoOtherUser(@Autowired ApplicationContext context) {
        assertThat(context.getBeansOfType(UserDetailsService.class)).isEmpty();
    }
}
