package io.gommage.api.session;

import io.gommage.jobstore.SessionRepository;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Ends, as WORKER_LOST, the sessions whose worker has sent no heartbeat for worker-gone-after. That
 * worker died or cannot reach the database, and nobody else can reach its sessions. If it comes
 * back, its own check sees that the rows have ended and removes the containers.
 *
 * <p>Safe with several API instances: the update only ends sessions that have not ended yet, so a
 * second instance doing the same finds nothing left to do.
 *
 * <p>At a fixed rate, so each run gets a thread of its own. Spring runs fixed-delay tasks on its
 * one scheduler thread, where a slow database would hold up the output streams' check too.
 */
@Component
public class LostWorkerCheck {

    private static final Logger log = LoggerFactory.getLogger(LostWorkerCheck.class);

    private final SessionRepository sessions;
    private final SessionProperties properties;

    public LostWorkerCheck(SessionRepository sessions, SessionProperties properties) {
        this.sessions = sessions;
        this.properties = properties;
    }

    /** @return how many sessions were ended */
    @Scheduled(
            fixedRateString = "${gommage.sessions.lost-worker-check-every}",
            initialDelayString = "${gommage.sessions.lost-worker-check-every}")
    public int run() {
        Instant now = Instant.now();
        try {
            int ended = sessions.endOnLostWorkers(now.minus(properties.workerGoneAfter()), now);
            if (ended > 0) {
                log.warn(
                        "Ended {} session(s) as WORKER_LOST: their worker sent no heartbeat for {}",
                        ended,
                        properties.workerGoneAfter());
            }
            return ended;
        } catch (RuntimeException e) {
            log.warn(
                    "Could not look for the sessions of lost workers. Trying again in {}",
                    properties.lostWorkerCheckEvery(),
                    e);
            return 0;
        }
    }
}
