package io.gommage.api.worker;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** @param goneAfter a worker whose last heartbeat is older counts as gone */
@ConfigurationProperties("gommage.workers")
public record WorkersProperties(Duration goneAfter, Duration lostCheckEvery) {
}
