package io.gommage.api.stream;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param endGrace normally the worker's END closes the streams well within this time
 * @param maxIdle for a job that has not ended: no output and no new client for this long
 */
@ConfigurationProperties("gommage.stream")
public record StreamProperties(Duration checkEvery, Duration endGrace, Duration keepEnded, Duration maxIdle) {
}
