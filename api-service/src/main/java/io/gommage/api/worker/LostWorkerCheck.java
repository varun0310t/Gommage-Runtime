package io.gommage.api.worker;

import io.gommage.api.messaging.JobPublisher;
import io.gommage.api.messaging.QueueUnavailableException;
import io.gommage.jobstore.JobRepository;
import io.gommage.jobstore.LostJob;
import io.gommage.jobstore.SessionRepository;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Ends what the workers that fell silent were doing. A worker that has sent no heartbeat for
 * gone-after died or cannot reach the database:
 *
 * <ul>
 *   <li>its sessions end as WORKER_LOST, since nobody else can reach them;
 *   <li>the jobs it was running fail as WORKER_LOST, and an END is sent for each, so clients
 *       watching one get its outcome. They are not run again: a job run twice would show its
 *       client two outputs, and a job that brought its worker down could bring the next one
 *       down too. The client can submit it again.
 * </ul>
 *
 * <p>A worker that was only slow and comes back runs its jobs to the end and cleans up after
 * them, but their results are dropped, because only a RUNNING job takes one. Its own session
 * check sees that the rows have ended and removes those containers. A worker that starts again
 * removes everything it left behind.
 *
 * <p>Safe with several API instances: every change is a conditional update, so an instance that
 * comes second finds nothing left to change, and only the instance whose update failed a job
 * sends its END.
 *
 * <p>At a fixed rate, so each run gets a thread of its own. Spring runs fixed-delay tasks on its
 * one scheduler thread, where a slow database would hold up the output streams' check too.
 */
@Component
public class LostWorkerCheck {

    private static final Logger log = LoggerFactory.getLogger(LostWorkerCheck.class);

    private final SessionRepository sessions;
    private final JobRepository jobs;
    private final JobPublisher publisher;
    private final WorkersProperties properties;

    public LostWorkerCheck(
            SessionRepository sessions, JobRepository jobs, JobPublisher publisher, WorkersProperties properties) {
        this.sessions = sessions;
        this.jobs = jobs;
        this.publisher = publisher;
        this.properties = properties;
    }

    @Scheduled(
            fixedRateString = "${gommage.workers.lost-check-every}",
            initialDelayString = "${gommage.workers.lost-check-every}")
    public void run() {
        Instant now = Instant.now();
        Instant seenBefore = now.minus(properties.goneAfter());
        // Each part catches its own errors, so one that fails does not keep the other from running.
        endSessions(seenBefore, now);
        failJobs(seenBefore, now);
    }

    private void endSessions(Instant seenBefore, Instant now) {
        try {
            int ended = sessions.endOnLostWorkers(seenBefore, now);
            if (ended > 0) {
                log.warn(
                        "Ended {} session(s) as WORKER_LOST: their worker sent no heartbeat for {}",
                        ended,
                        properties.goneAfter());
            }
        } catch (RuntimeException e) {
            log.warn(
                    "Could not look for the sessions of lost workers. Trying again in {}",
                    properties.lostCheckEvery(),
                    e);
        }
    }

    private void failJobs(Instant seenBefore, Instant now) {
        List<UUID> failed = new ArrayList<>();
        Set<String> lostWorkers = new TreeSet<>();
        try {
            for (LostJob job : jobs.findLostRunning(seenBefore)) {
                // 0 if the job ended in the meantime, or another API instance failed it first.
                if (jobs.failAsLost(job.getId(), job.getWorkerId(), now) == 1) {
                    failed.add(job.getId());
                    lostWorkers.add(job.getWorkerId());
                }
            }
        } catch (RuntimeException e) {
            log.warn(
                    "Could not look for the jobs of lost workers. Trying again in {}",
                    properties.lostCheckEvery(),
                    e);
        }
        if (!failed.isEmpty()) {
            log.warn(
                    "Failed {} job(s) as WORKER_LOST: their worker sent no heartbeat for {} ({})",
                    failed.size(),
                    properties.goneAfter(),
                    lostWorkers);
        }
        // Only once all the rows are right, so a slow Kafka does not keep a job RUNNING longer.
        for (UUID jobId : failed) {
            try {
                publisher.publishEnd(jobId);
            } catch (QueueUnavailableException e) {
                // Clients watching the job are told a few seconds late, by the check in JobStreams.
                log.warn("Job {} failed as WORKER_LOST, but the END for its watchers could not be sent", jobId, e);
            }
        }
    }
}
