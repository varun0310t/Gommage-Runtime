package io.gommage.api.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.gommage.api.session.SessionProperties.Size;
import java.util.LinkedHashMap;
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

    private static SessionProperties properties(Map<String, Size> sizes, String defaultSize) {
        return new SessionProperties(
                Map.of("python", Set.of("python")),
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
