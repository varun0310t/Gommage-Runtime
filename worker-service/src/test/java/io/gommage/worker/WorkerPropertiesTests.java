package io.gommage.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The checks on the gommage.worker settings. Plain objects, no Spring and no Docker. */
class WorkerPropertiesTests {

    private static final Duration FIVE_SECONDS = Duration.ofSeconds(5);

    @Test
    void aBlankUrlMeansTheDefault() {
        assertThat(new WorkerProperties("w1", 4, "  ", 8, FIVE_SECONDS).url()).isNull();
    }

    @Test
    void aTrailingSlashIsDropped() {
        assertThat(new WorkerProperties("w1", 4, "http://10.0.0.5:8081/", 8, FIVE_SECONDS).url())
                .isEqualTo("http://10.0.0.5:8081");
    }

    @Test
    void aUrlWithoutHttpOrAHostIsRefused() {
        assertThatThrownBy(() -> new WorkerProperties("w1", 4, "10.0.0.5:8081", 8, FIVE_SECONDS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("gommage.worker.url");
        assertThatThrownBy(() -> new WorkerProperties("w1", 4, "ftp://10.0.0.5", 8, FIVE_SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void zeroSessionsIsAllowedButFewerIsNot() {
        assertThat(new WorkerProperties("w1", 4, null, 0, FIVE_SECONDS).maxSessions()).isZero();
        assertThatThrownBy(() -> new WorkerProperties("w1", 4, null, -1, FIVE_SECONDS))
                .hasMessageContaining("gommage.worker.max-sessions");
    }

    @Test
    void theHeartbeatMustBeLongerThanZero() {
        assertThatThrownBy(() -> new WorkerProperties("w1", 4, null, 8, Duration.ZERO))
                .hasMessageContaining("gommage.worker.heartbeat-every");
    }
}
