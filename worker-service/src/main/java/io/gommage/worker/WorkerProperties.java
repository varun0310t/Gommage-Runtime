package io.gommage.worker;

import io.gommage.sandbox.WorkerIds;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param id the same again after a restart, which is how a worker finds what it had when it died
 * @param url how the API reaches this worker. Null means http://localhost:&lt;its port&gt;.
 * @param maxSessions 0 means none
 * @param sessionMemoryMb the memory and /workspace of this worker's sessions add up to at most this
 * @param maxWaitingExecs per session, while one runs. One more gets 429.
 */
@ConfigurationProperties("gommage.worker")
public record WorkerProperties(
        String id,
        int concurrency,
        String url,
        @DefaultValue("8") int maxSessions,
        @DefaultValue("3072") int sessionMemoryMb,
        @DefaultValue("5s") Duration heartbeatEvery,
        @DefaultValue("30s") Duration sessionCheckEvery,
        @DefaultValue("4") int maxWaitingExecs) {

    public WorkerProperties {
        if (id == null || id.isBlank()) {
            id = hostName();
        }
        // It names this worker's folder on the host, so it is checked before anything uses it.
        if (!WorkerIds.isValid(id)) {
            throw new IllegalArgumentException("gommage.worker.id is not valid: " + id + ". " + WorkerIds.RULE);
        }
        if (concurrency < 1) {
            throw new IllegalArgumentException("gommage.worker.concurrency must be at least 1, but was: " + concurrency);
        }
        url = checkedUrl(url);
        if (maxSessions < 0) {
            throw new IllegalArgumentException("gommage.worker.max-sessions must not be negative, but was: " + maxSessions);
        }
        if (sessionMemoryMb < 0) {
            throw new IllegalArgumentException(
                    "gommage.worker.session-memory-mb must not be negative, but was: " + sessionMemoryMb);
        }
        if (heartbeatEvery == null || heartbeatEvery.isNegative() || heartbeatEvery.isZero()) {
            throw new IllegalArgumentException(
                    "gommage.worker.heartbeat-every must be longer than zero, but was: " + heartbeatEvery);
        }
        if (sessionCheckEvery == null || sessionCheckEvery.isNegative() || sessionCheckEvery.isZero()) {
            throw new IllegalArgumentException(
                    "gommage.worker.session-check-every must be longer than zero, but was: " + sessionCheckEvery);
        }
        if (maxWaitingExecs < 0) {
            throw new IllegalArgumentException(
                    "gommage.worker.max-waiting-execs must not be negative, but was: " + maxWaitingExecs);
        }
    }

    /** Without a trailing slash, so paths can be added to it as they are. */
    private static String checkedUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String trimmed = url.strip();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("gommage.worker.url is not a valid URL: " + trimmed, e);
        }
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getHost() == null) {
            throw new IllegalArgumentException(
                    "gommage.worker.url must be an http or https URL with a host, such as http://10.0.0.5:8081, but was: "
                            + trimmed);
        }
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    private static String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            throw new IllegalStateException(
                    "Could not find the host name to use as worker id. Set gommage.worker.id.", e);
        }
    }
}
