package io.gommage.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.gommage.api.session.SessionProperties.Environment;
import io.gommage.api.session.SessionProperties.Size;
import io.gommage.common.session.NetworkLevel;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SessionPropertiesTests {

    private static final Size SMALL = new Size(500, 512, 256, 64);
    private static final Size LARGE = new Size(2000, 2048, 1024, 256);

    @Test
    void theSizesKeepTheOrderTheyWereGivenIn() {
        Map<String, Size> sizes = new LinkedHashMap<>();
        sizes.put("small", SMALL);
        sizes.put("large", LARGE);
        sizes.put("medium", new Size(1000, 1024, 512, 128));

        assertThat(properties(sizes, "small").sizes().keySet()).containsExactly("small", "large", "medium");
    }

    @Test
    void aDefaultSizeThatIsNotOneOfTheSizesStopsStartup() {
        assertThatThrownBy(() -> properties(Map.of("small", SMALL), "medium"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("gommage.sessions.default-size must be one of [small], but was: medium");
        assertThatThrownBy(() -> properties(null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("gommage.sessions.default-size must be one of [], but was: null");
    }

    @Test
    void aSizeWithANumberBelowOneStopsStartup() {
        assertThatThrownBy(() -> properties(Map.of("small", SMALL, "broken", new Size(500, 512, 0, 64)), "small"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("gommage.sessions.sizes.broken: ");
    }

    @Test
    void anEnvironmentHasNoNetworkUnlessItSaysSo() {
        SessionProperties properties = withEnvironment(new Environment(Set.of("python"), null, null));

        assertThat(properties.environments().get("env").network()).isEqualTo(NetworkLevel.OFF);
        assertThat(properties.environments().get("env").allowedHosts()).isEmpty();
    }

    @Test
    void anAllowlistEnvironmentKeepsItsHostsCheckedAndInLowerCase() {
        SessionProperties properties = withEnvironment(
                new Environment(Set.of("python"), NetworkLevel.ALLOWLIST, List.of("PyPI.org", "*.pythonhosted.org")));

        assertThat(properties.environments().get("env").allowedHosts()).containsExactly("pypi.org", "*.pythonhosted.org");
    }

    @Test
    void anEnvironmentWhoseHostsBreakTheRulesStopsStartupNamingIt() {
        assertThatThrownBy(() -> withEnvironment(new Environment(Set.of("python"), NetworkLevel.ALLOWLIST, List.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("gommage.sessions.environments.env: an ALLOWLIST network needs at least one allowed host");
        assertThatThrownBy(() -> withEnvironment(
                        new Environment(Set.of("python"), NetworkLevel.PUBLIC, List.of("pypi.org"))))
                .hasMessage(
                        "gommage.sessions.environments.env: allowed hosts are only for an ALLOWLIST network, not PUBLIC");
        assertThatThrownBy(() -> withEnvironment(
                        new Environment(Set.of("python"), NetworkLevel.ALLOWLIST, List.of("pypi.org:443"))))
                .hasMessage("gommage.sessions.environments.env: 'pypi.org:443' must be a bare hostname such as "
                        + "pypi.org, without a scheme, port or path");
    }

    private static SessionProperties withEnvironment(Environment environment) {
        return properties(Map.of("env", environment), Map.of("small", SMALL), "small");
    }

    private static SessionProperties properties(Map<String, Size> sizes, String defaultSize) {
        return properties(Map.of("python", new Environment(Set.of("python"), null, null)), sizes, defaultSize);
    }

    private static SessionProperties properties(
            Map<String, Environment> environments, Map<String, Size> sizes, String defaultSize) {
        return new SessionProperties(
                environments,
                sizes,
                defaultSize,
                65536,
                new SessionProperties.Limits(600, 3600),
                new SessionProperties.Limits(600, 3600),
                new SessionProperties.ExecTimeout(10, 60),
                4,
                1024);
    }
}
