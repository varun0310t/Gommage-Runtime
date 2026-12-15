package io.gommage.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class WorkerPropertiesTests {

    private static final Duration FIVE_SECONDS = Duration.ofSeconds(5);
    private static final Duration THIRTY_SECONDS = Duration.ofSeconds(30);

    @Test
    void aBlankUrlMeansTheDefault() {
        assertThat(properties("  ", 8, FIVE_SECONDS).url()).isNull();
    }

    @Test
    void aTrailingSlashIsDropped() {
        assertThat(properties("http://10.0.0.5:8081/", 8, FIVE_SECONDS).url()).isEqualTo("http://10.0.0.5:8081");
    }

    @Test
    void aUrlWithoutHttpOrAHostIsRefused() {
        assertThatThrownBy(() -> properties("10.0.0.5:8081", 8, FIVE_SECONDS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("gommage.worker.url");
        assertThatThrownBy(() -> properties("ftp://10.0.0.5", 8, FIVE_SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void zeroSessionsIsAllowedButFewerIsNot() {
        assertThat(properties(null, 0, FIVE_SECONDS).maxSessions()).isZero();
        assertThatThrownBy(() -> properties(null, -1, FIVE_SECONDS))
                .hasMessageContaining("gommage.worker.max-sessions");
    }

    @Test
    void noSessionMemoryIsAllowedButLessIsNot() {
        assertThat(new WorkerProperties("w1", 4, null, 8, 0, FIVE_SECONDS, THIRTY_SECONDS, 4).sessionMemoryMb())
                .isZero();
        assertThatThrownBy(() -> new WorkerProperties("w1", 4, null, 8, -1, FIVE_SECONDS, THIRTY_SECONDS, 4))
                .hasMessageContaining("gommage.worker.session-memory-mb");
    }

    @Test
    void theHeartbeatMustBeLongerThanZero() {
        assertThatThrownBy(() -> properties(null, 8, Duration.ZERO))
                .hasMessageContaining("gommage.worker.heartbeat-every");
    }

    @Test
    void theSessionCheckMustBeLongerThanZero() {
        assertThatThrownBy(() -> new WorkerProperties("w1", 4, null, 8, 3072, FIVE_SECONDS, Duration.ZERO, 4))
                .hasMessageContaining("gommage.worker.session-check-every");
    }

    @Test
    void noWaitingExecsIsAllowedButFewerIsNot() {
        assertThat(new WorkerProperties("w1", 4, null, 8, 3072, FIVE_SECONDS, THIRTY_SECONDS, 0).maxWaitingExecs())
                .isZero();
        assertThatThrownBy(() -> new WorkerProperties("w1", 4, null, 8, 3072, FIVE_SECONDS, THIRTY_SECONDS, -1))
                .hasMessageContaining("gommage.worker.max-waiting-execs");
    }

    @Test
    void anIdThatIsNotAPlainNameIsRefused() {
        for (String id : new String[] {"../w1", "w1/x", ".hidden", "w 1", "w".repeat(65)}) {
            assertThatThrownBy(() -> new WorkerProperties(id, 4, null, 8, 3072, FIVE_SECONDS, THIRTY_SECONDS, 4))
                    .as(id)
                    .hasMessageContaining("gommage.worker.id");
        }
        assertThat(new WorkerProperties("worker-2.eu_1", 4, null, 8, 3072, FIVE_SECONDS, THIRTY_SECONDS, 4).id())
                .isEqualTo("worker-2.eu_1");
    }

    private static WorkerProperties properties(String url, int maxSessions, Duration heartbeatEvery) {
        return new WorkerProperties("w1", 4, url, maxSessions, 3072, heartbeatEvery, THIRTY_SECONDS, 4);
    }
}
