package io.gommage.worker;

import io.gommage.jobstore.WorkerRepository;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps this worker's row in the workers table, so the API can find it and send it sessions, and
 * knows that the jobs it is running are still being run.
 *
 * <p>The row says where this worker's internal HTTP port is, so it is written once that port is
 * open. After that a heartbeat refreshes it every few seconds; the API counts a worker whose row
 * has not been refreshed for about three heartbeats as gone, ends its sessions and fails the jobs
 * it was running. A heartbeat that fails, such as while the database is down, is logged and tried
 * again on the next one. Without a web server, as in tests that do not start one, nothing is
 * written at all, so an API would count this worker as gone.
 *
 * <p>The heartbeat runs at a fixed rate, so each one runs on a thread of its own. Spring runs
 * fixed-delay tasks on its one scheduler thread, where anything slow, such as a session check
 * waiting for Docker, would hold the heartbeat up until the API counted this worker as gone. Two
 * heartbeats that overlap do no harm: each only writes the time.
 */
@Component
public class WorkerRegistration {

    private static final Logger log = LoggerFactory.getLogger(WorkerRegistration.class);

    private final WorkerRepository workers;
    private final WorkerProperties properties;

    /** Where the API reaches this worker. Null until the HTTP port is open. */
    private volatile String url;

    /** Whether this run has written its row. Until it has, a heartbeat registers instead. */
    private volatile boolean registered;

    public WorkerRegistration(WorkerRepository workers, WorkerProperties properties) {
        this.workers = workers;
        this.properties = properties;
    }

    @EventListener
    public void onWebServerInitialized(WebServerInitializedEvent event) {
        url = properties.url() != null ? properties.url() : "http://localhost:" + event.getWebServer().getPort();
        register();
    }

    @Scheduled(
            fixedRateString = "${gommage.worker.heartbeat-every}",
            initialDelayString = "${gommage.worker.heartbeat-every}")
    public void heartbeat() {
        if (url == null) {
            return;
        }
        if (!registered) {
            // The first try failed, and the row may still hold an address from an earlier run.
            register();
            return;
        }
        try {
            if (workers.heartbeat(properties.id(), Instant.now()) == 0) {
                log.warn("Worker {} had no row in the workers table any more, so it registers again", properties.id());
                registered = false;
                register();
            }
        } catch (RuntimeException e) {
            log.warn(
                    "Could not send the heartbeat of worker {}. Trying again in {}",
                    properties.id(),
                    properties.heartbeatEvery(),
                    e);
        }
    }

    /** Where the API reaches this worker, or null before the HTTP port is open. */
    public String url() {
        return url;
    }

    private void register() {
        try {
            workers.register(properties.id(), url, properties.maxSessions(), Instant.now());
            registered = true;
            log.info(
                    "Worker {} registered at {} with room for {} session(s)",
                    properties.id(),
                    url,
                    properties.maxSessions());
        } catch (RuntimeException e) {
            log.warn("Could not register worker {}. The next heartbeat tries again", properties.id(), e);
        }
    }
}
