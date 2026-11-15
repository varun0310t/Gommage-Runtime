package io.gommage.worker;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The gommage.worker settings in application.yaml.
 *
 * @param id names this worker in the jobs it claims. Different for every worker, and the same
 *     again after a restart, which is how a worker finds the jobs it was running when it died.
 * @param concurrency how many jobs this worker runs at the same time
 */
@ConfigurationProperties("gommage.worker")
public record WorkerProperties(String id, int concurrency) {

    public WorkerProperties {
        if (id == null || id.isBlank()) {
            id = hostName();
        }
        if (concurrency < 1) {
            throw new IllegalArgumentException("gommage.worker.concurrency must be at least 1, but was: " + concurrency);
        }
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
