package io.gommage.worker;

import io.gommage.common.session.NetworkLevel;
import io.gommage.jobstore.WorkerRepository;
import io.gommage.sandbox.SandboxProperties;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The row says where the internal port is, so it is written once that port is open. Without a web
 * server, as in some tests, nothing is written, and an API would count this worker as gone.
 *
 * <p>At a fixed rate, so each heartbeat gets a thread of its own. On Spring's one scheduler thread,
 * a slow session check could hold it up until the API counted this worker as gone. Overlapping
 * heartbeats do no harm: each only writes the time.
 */
@Component
public class WorkerRegistration {

    private static final Logger log = LoggerFactory.getLogger(WorkerRegistration.class);

    private final WorkerRepository workers;
    private final WorkerProperties properties;
    private final AccessKey accessKey;
    private final NetworkLevel maxNetwork;

    /** Null until the HTTP port is open. */
    private volatile String url;

    /** Until this run has written its row, a heartbeat registers instead. */
    private volatile boolean registered;

    public WorkerRegistration(
            WorkerRepository workers,
            WorkerProperties properties,
            AccessKey accessKey,
            SandboxProperties sandboxProperties) {
        this.workers = workers;
        this.properties = properties;
        this.accessKey = accessKey;
        this.maxNetwork = maxNetwork(sandboxProperties.egress());
    }

    /** The widest network access this worker gives sessions, which the API places them by. */
    static NetworkLevel maxNetwork(SandboxProperties.Egress egress) {
        if (!egress.enabled()) {
            return NetworkLevel.OFF;
        }
        return egress.allowPublic() ? NetworkLevel.PUBLIC : NetworkLevel.ALLOWLIST;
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

    public String url() {
        return url;
    }

    private void register() {
        try {
            workers.register(
                    properties.id(),
                    url,
                    accessKey.value(),
                    properties.maxSessions(),
                    properties.sessionMemoryMb(),
                    maxNetwork,
                    Instant.now());
            registered = true;
            log.info(
                    "Worker {} registered at {} with room for {} session(s) and {} MB, network access {}",
                    properties.id(),
                    url,
                    properties.maxSessions(),
                    properties.sessionMemoryMb(),
                    maxNetwork);
        } catch (RuntimeException e) {
            log.warn("Could not register worker {}. The next heartbeat tries again", properties.id(), e);
        }
    }
}
