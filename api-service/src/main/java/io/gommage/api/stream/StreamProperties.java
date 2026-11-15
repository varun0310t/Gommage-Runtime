package io.gommage.api.stream;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The gommage.stream settings in application.yaml, for the live output streams.
 *
 * @param checkEvery how often the open streams are looked after: a keep-alive is sent, ended jobs
 *     are noticed and old output is dropped
 * @param endGrace how long after a job's final status the check waits before it closes the job's
 *     streams itself. Normally the worker's END message does that well within this time.
 * @param keepEnded how long a job's output stays in memory after the job has ended
 * @param maxIdle how long a job that has not ended may go without output or a new client before
 *     its output is dropped from memory
 */
@ConfigurationProperties("gommage.stream")
public record StreamProperties(Duration checkEvery, Duration endGrace, Duration keepEnded, Duration maxIdle) {
}
