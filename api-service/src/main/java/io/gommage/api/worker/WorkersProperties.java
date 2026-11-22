package io.gommage.api.worker;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The gommage.workers settings in application.yaml: when the API counts a worker as gone. Each
 * worker refreshes its row in the workers table with a heartbeat, every 5 seconds by default.
 *
 * @param goneAfter a worker whose last heartbeat is older than this counts as gone. Its sessions
 *     end and the jobs it was running fail, both as WORKER_LOST, and no new session is placed on
 *     it.
 * @param lostCheckEvery how often the API looks for the sessions and running jobs of gone workers
 */
@ConfigurationProperties("gommage.workers")
public record WorkersProperties(Duration goneAfter, Duration lostCheckEvery) {
}
