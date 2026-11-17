package io.gommage.api.stream;

import io.gommage.common.messaging.JobOutputMessage;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter.SseEventBuilder;

/**
 * The live output of jobs, for clients that watch a job while it runs.
 *
 * <p>For every job that is producing output, this keeps the pieces received so far and the
 * clients connected to it. A new piece is stored and sent to those clients. A client that
 * connects later first gets the stored pieces and then the new ones as they come.
 *
 * <p>All of it lives in memory and only for a while: once a job has ended, its complete output is
 * in the database and the copy here is dropped. The database stays the source of truth. This
 * class only makes the output visible sooner.
 */
@Component
public class JobStreams {

    private static final Logger log = LoggerFactory.getLogger(JobStreams.class);

    /** A connection is closed after this long. A client that still wants the job connects again. */
    private static final long CONNECTION_LIMIT_MILLIS = 30 * 60 * 1000L;

    private final JobRepository jobs;
    private final StreamProperties properties;
    private final Map<UUID, JobStream> streams = new ConcurrentHashMap<>();

    public JobStreams(JobRepository jobs, StreamProperties properties) {
        this.jobs = jobs;
        this.properties = properties;
    }

    /**
     * Connects a client to a job.
     *
     * @param job the job as it is in the database right now
     * @param lastEventId the number of the last piece the client already has, when it is
     *     connecting again after a dropped connection. 0 for a client that has nothing yet.
     */
    public SseEmitter open(Job job, long lastEventId) {
        SseEmitter client = new SseEmitter(CONNECTION_LIMIT_MILLIS);
        if (job.getStatus().isFinal()) {
            if (lastEventId == 0) {
                // The complete output is in the database. Nothing here could be more complete.
                sendStoredResult(client, job);
                return client;
            }
            if (!streams.containsKey(job.getId())) {
                // The client has part of the output and the rest is not in memory any more. The
                // pieces cannot be picked out of the stored result, so it only learns the outcome.
                send(client, doneEvent(DoneEvent.from(job)));
                close(client);
                return client;
            }
        }
        while (true) {
            JobStream stream = streams.computeIfAbsent(job.getId(), id -> new JobStream());
            if (stream.join(client, lastEventId)) {
                return client;
            }
            // Dropped by the check in the moment between finding it and joining it. Start afresh.
            streams.remove(job.getId(), stream);
        }
    }

    /** Stores a piece of output and sends it to the clients watching the job. */
    void add(JobOutputMessage piece) {
        streams.computeIfAbsent(piece.jobId(), id -> new JobStream()).add(piece);
    }

    /**
     * Ends the streams of a job: sends the done event and closes the connections. Does nothing if
     * the job is not in a final status in the database, because then there is no outcome to send
     * yet; the check comes back to it.
     */
    void end(UUID jobId) {
        Job job = jobs.findById(jobId).orElse(null);
        if (job == null || !job.getStatus().isFinal()) {
            log.warn("Told that job {} has ended, but the database does not say so. Leaving its streams open.", jobId);
            return;
        }
        // Also when nobody is watching: a client that is connecting at this very moment then
        // finds the job ended here instead of waiting for an end that has already passed.
        streams.computeIfAbsent(jobId, id -> new JobStream()).end(DoneEvent.from(job));
    }

    /**
     * Looks after the open streams, every few seconds:
     *
     * <ul>
     *   <li>sends a keep-alive, so that connections with nothing to report are not cut by a proxy,
     *       and clients that have gone away are noticed;
     *   <li>ends the streams of jobs that are final in the database but whose END message never
     *       came, for example because Kafka lost it or the worker died;
     *   <li>drops output that is not needed any more.
     * </ul>
     */
    @Scheduled(fixedDelayString = "${gommage.stream.check-every}")
    void check() {
        Instant now = Instant.now();
        List<UUID> open = new ArrayList<>();
        streams.forEach((jobId, stream) -> {
            stream.keepAlive();
            if (stream.dropIfOld(now)) {
                streams.remove(jobId, stream);
            } else if (stream.isOpen()) {
                open.add(jobId);
            }
        });
        if (open.isEmpty()) {
            return;
        }
        try {
            for (UUID jobId : jobs.findIdsFinishedBefore(open, now.minus(properties.endGrace()))) {
                end(jobId);
            }
        } catch (RuntimeException e) {
            log.warn("Could not check which watched jobs have ended. Trying again at the next check.", e);
        }
    }

    /**
     * On shutdown, closes every connection. The web server waits for requests in progress before
     * it stops, and a stream is a request that would otherwise stay in progress for a long time.
     * This runs on the "context closed" event, which comes before the web server begins to stop.
     */
    @EventListener(ContextClosedEvent.class)
    void closeAll() {
        streams.values().forEach(JobStream::drop);
        streams.clear();
    }

    /** Whether anything is held in memory for the job. */
    boolean knows(UUID jobId) {
        return streams.containsKey(jobId);
    }

    /** For a job that had already ended when the client connected: its stored output, then done. */
    private static void sendStoredResult(SseEmitter client, Job job) {
        if (job.getStdout() != null && !job.getStdout().isEmpty()) {
            send(client, SseEmitter.event().name("stdout").data(new OutputEvent(job.getStdout()), MediaType.APPLICATION_JSON));
        }
        if (job.getStderr() != null && !job.getStderr().isEmpty()) {
            send(client, SseEmitter.event().name("stderr").data(new OutputEvent(job.getStderr()), MediaType.APPLICATION_JSON));
        }
        send(client, doneEvent(DoneEvent.from(job)));
        close(client);
    }

    /**
     * The text goes out as JSON, not as it is: an event's data cannot contain a bare line break,
     * and output is full of them.
     */
    private static SseEventBuilder pieceEvent(JobOutputMessage piece) {
        return SseEmitter.event()
                .id(Long.toString(piece.seq()))
                .name(piece.kind() == JobOutputMessage.Kind.STDERR ? "stderr" : "stdout")
                .data(new OutputEvent(piece.data()), MediaType.APPLICATION_JSON);
    }

    private static SseEventBuilder doneEvent(DoneEvent done) {
        return SseEmitter.event().name("done").data(done, MediaType.APPLICATION_JSON);
    }

    /** @return false if the client is gone */
    private static boolean send(SseEmitter client, SseEventBuilder event) {
        try {
            client.send(event);
            return true;
        } catch (IOException | RuntimeException e) {
            // The connection is broken or already closed. The server cleans it up by itself.
            return false;
        }
    }

    private static void close(SseEmitter client) {
        try {
            client.complete();
        } catch (RuntimeException e) {
            // The connection is already gone.
        }
    }

    private enum State {
        /** The job has not ended, as far as this instance knows. */
        OPEN,
        /** The done event has been sent. Kept for a while for clients that connect late. */
        ENDED,
        /** Removed from memory. A client that still finds it has to look again. */
        DROPPED
    }

    /** One job's pieces and clients. Every method takes the lock, so they run one at a time. */
    private final class JobStream {

        private final List<JobOutputMessage> pieces = new ArrayList<>();
        private final List<SseEmitter> clients = new ArrayList<>();
        private State state = State.OPEN;
        private long lastSeq;
        private Instant lastActivity = Instant.now();
        private Instant endedAt;
        private DoneEvent done;

        /**
         * Sends the client the pieces it does not have yet and adds it to the clients. Both under
         * one lock, so no piece can slip in between and be missed or sent twice.
         *
         * @return false if this stream has been dropped and the caller has to look again
         */
        synchronized boolean join(SseEmitter client, long after) {
            if (state == State.DROPPED) {
                return false;
            }
            lastActivity = Instant.now();
            for (JobOutputMessage piece : pieces) {
                if (piece.seq() > after && !send(client, pieceEvent(piece))) {
                    return true;
                }
            }
            if (state == State.ENDED) {
                send(client, doneEvent(done));
                close(client);
            } else {
                clients.add(client);
                // Runs however the connection ends: closed by the client, an error or the time limit.
                client.onCompletion(() -> leave(client));
            }
            return true;
        }

        private synchronized void leave(SseEmitter client) {
            clients.remove(client);
        }

        synchronized void add(JobOutputMessage piece) {
            // Kafka can deliver a message twice. The number tells a repeat from a new piece.
            if (state != State.OPEN || piece.seq() <= lastSeq) {
                return;
            }
            pieces.add(piece);
            lastSeq = piece.seq();
            lastActivity = Instant.now();
            clients.removeIf(client -> !send(client, pieceEvent(piece)));
        }

        synchronized void end(DoneEvent outcome) {
            if (state != State.OPEN) {
                return;
            }
            state = State.ENDED;
            endedAt = Instant.now();
            done = outcome;
            for (SseEmitter client : clients) {
                send(client, doneEvent(outcome));
                close(client);
            }
            clients.clear();
        }

        synchronized void keepAlive() {
            clients.removeIf(client -> !send(client, SseEmitter.event().comment("keep-alive")));
        }

        synchronized boolean isOpen() {
            return state == State.OPEN;
        }

        /** @return true if this stream was dropped and has to be taken out of the map */
        synchronized boolean dropIfOld(Instant now) {
            boolean old =
                    switch (state) {
                        case ENDED -> endedAt.isBefore(now.minus(properties.keepEnded()));
                        case OPEN -> lastActivity.isBefore(now.minus(properties.maxIdle()));
                        case DROPPED -> true;
                    };
            if (old) {
                drop();
            }
            return old;
        }

        synchronized void drop() {
            state = State.DROPPED;
            clients.forEach(JobStreams::close);
            clients.clear();
            pieces.clear();
        }
    }
}
