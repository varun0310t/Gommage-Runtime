package io.gommage.api.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.gommage.api.TestcontainersConfiguration;
import io.gommage.common.job.JobStatus;
import io.gommage.common.messaging.JobOutputMessage;
import io.gommage.common.messaging.JobOutputMessage.Kind;
import io.gommage.common.messaging.Topics;
import io.gommage.jobstore.Job;
import io.gommage.jobstore.JobRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Watches jobs over real HTTP connections, against a real PostgreSQL and a real Kafka. There is
 * no worker here. Each test plays the worker: it puts output messages on the topic and writes
 * statuses to the database, as a worker would.
 *
 * <p>The check that looks after the streams runs far more often here than in production, so the
 * tests that depend on it do not have to wait long. The lost-worker check runs only after an hour:
 * the jobs these tests claim name a worker that has no row, so it would fail them as WORKER_LOST.
 */
@SpringBootTest(
        webEnvironment = WebEnvironment.RANDOM_PORT,
        properties = {
            "gommage.stream.check-every=300ms",
            "gommage.stream.end-grace=1s",
            "gommage.workers.lost-check-every=1h"
        })
@Import(TestcontainersConfiguration.class)
class JobStreamTests {

    private static final String WORKER = "some-worker";

    private static boolean apiReadsTheOutputTopic;

    private final HttpClient http =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    @LocalServerPort
    private int port;

    @Autowired
    private JobRepository jobs;

    @Autowired
    private JobStreams streams;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Autowired
    private JsonMapper json;

    /**
     * The API reads the output topic from "now", and "now" is only settled a moment after the
     * application has started. A message sent before that is never seen. So before the first
     * test, a made-up piece is sent again and again until one gets through.
     */
    @BeforeEach
    void waitUntilTheApiReadsTheOutputTopic() {
        if (!apiReadsTheOutputTopic) {
            UUID probe = UUID.randomUUID();
            await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(200)).until(() -> {
                piece(probe, 1, Kind.STDOUT, "probe");
                return streams.knows(probe);
            });
            apiReadsTheOutputTopic = true;
        }
    }

    // ---- watching a job while it runs ---------------------------------------------------------

    @Test
    void outputArrivesPieceByPieceThenDoneAndTheConnectionCloses() throws Exception {
        UUID id = runningJob();
        try (Watcher watcher = watch(id)) {
            assertThat(watcher.status).isEqualTo(200);
            assertThat(watcher.contentType).startsWith("text/event-stream");

            piece(id, 1, Kind.STDOUT, "one\n");
            assertThat(watcher.next()).isEqualTo(new Event("1", "stdout", "{\"text\":\"one\\n\"}"));

            piece(id, 2, Kind.STDERR, "careful\n");
            assertThat(watcher.next()).isEqualTo(new Event("2", "stderr", "{\"text\":\"careful\\n\"}"));

            finish(id, "one\n", "careful\n");
            end(id);
            Event done = watcher.next();
            assertThat(done.name()).isEqualTo("done");
            assertThat(done.id()).isNull();
            JsonNode outcome = json.readTree(done.data());
            assertThat(outcome.get("status").asString()).isEqualTo("SUCCEEDED");
            assertThat(outcome.get("failureReason").isNull()).isTrue();
            assertThat(outcome.get("exitCode").asInt()).isZero();
            assertThat(outcome.get("durationMs").asLong()).isEqualTo(12);
            assertThat(outcome.get("outputTruncated").asBoolean()).isFalse();

            assertThat(watcher.next()).isEqualTo(Event.CLOSED);
        }
    }

    @Test
    void aClientThatConnectsMidRunGetsEverythingFromTheStart() throws Exception {
        UUID id = runningJob();
        try (Watcher early = watch(id)) {
            piece(id, 1, Kind.STDOUT, "one\n");
            piece(id, 2, Kind.STDOUT, "two\n");
            assertThat(early.next().id()).isEqualTo("1");
            assertThat(early.next().id()).isEqualTo("2");

            try (Watcher late = watch(id)) {
                assertThat(late.next()).isEqualTo(new Event("1", "stdout", "{\"text\":\"one\\n\"}"));
                assertThat(late.next()).isEqualTo(new Event("2", "stdout", "{\"text\":\"two\\n\"}"));

                piece(id, 3, Kind.STDOUT, "three\n");
                assertThat(early.next().id()).isEqualTo("3");
                assertThat(late.next().id()).isEqualTo("3");
            }
        }
    }

    @Test
    void aClientThatConnectsAgainGoesOnAfterTheLastPieceItHas() throws Exception {
        UUID id = runningJob();
        try (Watcher first = watch(id)) {
            piece(id, 1, Kind.STDOUT, "one\n");
            piece(id, 2, Kind.STDOUT, "two\n");
            piece(id, 3, Kind.STDOUT, "three\n");
            first.next();
            first.next();
            first.next();
        }

        try (Watcher again = watch(id, "2")) {
            assertThat(again.next()).isEqualTo(new Event("3", "stdout", "{\"text\":\"three\\n\"}"));

            // And it works across the end of the job, for as long as the pieces are in memory.
            finish(id, "one\ntwo\nthree\n", "");
            end(id);
            assertThat(again.next().name()).isEqualTo("done");
        }
        try (Watcher afterTheEnd = watch(id, "1")) {
            assertThat(afterTheEnd.next().id()).isEqualTo("2");
            assertThat(afterTheEnd.next().id()).isEqualTo("3");
            assertThat(afterTheEnd.next().name()).isEqualTo("done");
            assertThat(afterTheEnd.next()).isEqualTo(Event.CLOSED);
        }
    }

    @Test
    void aPieceThatKafkaDeliversTwiceIsShownOnce() throws Exception {
        UUID id = runningJob();
        try (Watcher watcher = watch(id)) {
            piece(id, 1, Kind.STDOUT, "one\n");
            piece(id, 1, Kind.STDOUT, "one\n");
            piece(id, 2, Kind.STDOUT, "two\n");

            assertThat(watcher.next().id()).isEqualTo("1");
            assertThat(watcher.next().id()).isEqualTo("2");
        }
    }

    @Test
    void aQuietConnectionGetsKeepAlives() throws Exception {
        UUID id = runningJob();
        try (Watcher watcher = watch(id)) {
            await().atMost(Duration.ofSeconds(10)).until(() -> watcher.keepAlives.get() >= 2);
        }
    }

    // ---- how a stream ends ----------------------------------------------------------------------

    @Test
    void cancellingAJobEndsItsStreamsWithCancelled() throws Exception {
        UUID id = jobs.save(python()).getId(); // still QUEUED, so no worker will ever speak for it
        try (Watcher watcher = watch(id)) {
            HttpResponse<String> cancelled = http.send(
                    HttpRequest.newBuilder(uri("/api/v1/jobs/" + id + "/cancel"))
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(cancelled.statusCode()).isEqualTo(202);

            Event done = watcher.next();
            assertThat(done.name()).isEqualTo("done");
            assertThat(json.readTree(done.data()).get("status").asString()).isEqualTo("CANCELLED");
            assertThat(watcher.next()).isEqualTo(Event.CLOSED);
        }
    }

    @Test
    void aJobThatEndedWithoutAnEndMessageIsNoticedByTheCheck() throws Exception {
        UUID id = runningJob();
        try (Watcher watcher = watch(id)) {
            piece(id, 1, Kind.STDOUT, "one\n");
            assertThat(watcher.next().id()).isEqualTo("1");

            // The worker died: its job is failed in the database, and nobody sends an END.
            jobs.failAsLost(id, WORKER, Instant.now());

            Event done = watcher.next();
            assertThat(done.name()).isEqualTo("done");
            JsonNode outcome = json.readTree(done.data());
            assertThat(outcome.get("status").asString()).isEqualTo("FAILED");
            assertThat(outcome.get("failureReason").asString()).isEqualTo("WORKER_LOST");
            assertThat(watcher.next()).isEqualTo(Event.CLOSED);
        }
    }

    @Test
    void anEndMessageForAJobThatIsStillRunningIsIgnored() throws Exception {
        UUID id = runningJob();
        try (Watcher watcher = watch(id)) {
            end(id);
            piece(id, 1, Kind.STDOUT, "still here\n");

            // Messages of one job are read in order, so the END was dealt with before this piece.
            assertThat(watcher.next()).isEqualTo(new Event("1", "stdout", "{\"text\":\"still here\\n\"}"));
        }
    }

    // ---- watching a job that has already ended --------------------------------------------------

    @Test
    void aFinishedJobAnswersWithItsStoredOutputAndDone() throws Exception {
        UUID id = runningJob();
        finish(id, "line 1\nline 2\n", "a warning\n");

        try (Watcher watcher = watch(id)) {
            assertThat(watcher.next()).isEqualTo(new Event(null, "stdout", "{\"text\":\"line 1\\nline 2\\n\"}"));
            assertThat(watcher.next()).isEqualTo(new Event(null, "stderr", "{\"text\":\"a warning\\n\"}"));
            assertThat(watcher.next().name()).isEqualTo("done");
            assertThat(watcher.next()).isEqualTo(Event.CLOSED);
        }
    }

    @Test
    void aFinishedJobWithNoOutputAnswersWithDoneOnly() throws Exception {
        UUID id = runningJob();
        finish(id, "", "");

        try (Watcher watcher = watch(id)) {
            assertThat(watcher.next().name()).isEqualTo("done");
            assertThat(watcher.next()).isEqualTo(Event.CLOSED);
        }
    }

    @Test
    void connectingAgainToAJobWhoseOutputIsNoLongerInMemoryGivesDoneOnly() throws Exception {
        UUID id = runningJob();
        finish(id, "line 1\nline 2\n", "");

        try (Watcher watcher = watch(id, "1")) {
            assertThat(watcher.next().name()).isEqualTo("done");
            assertThat(watcher.next()).isEqualTo(Event.CLOSED);
        }
    }

    // ---- errors -----------------------------------------------------------------------------

    @Test
    void anUnknownJobIs404() throws Exception {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(uri("/api/v1/jobs/" + UUID.randomUUID() + "/stream"))
                        .header("Accept", "text/event-stream")
                        .build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.headers().firstValue("Content-Type")).hasValue("application/problem+json");
        assertThat(json.readTree(response.body()).get("status").asInt()).isEqualTo(404);
    }

    @Test
    void anIdThatIsNotAUuidIs400() throws Exception {
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(uri("/api/v1/jobs/not-a-uuid/stream")).build(),
                HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).isEqualTo(400);
    }

    // ---- helpers ----------------------------------------------------------------------------

    private static Job python() {
        return new Job("python", "print('hello')", null, 500, 256, 10);
    }

    /** A job in the state a worker leaves it in while it runs the job. */
    private UUID runningJob() {
        UUID id = jobs.save(python()).getId();
        jobs.claim(id, WORKER, Instant.now());
        return id;
    }

    /** Writes a result to the database, as the worker does before it sends END. */
    private void finish(UUID id, String stdout, String stderr) {
        assertThat(jobs.finish(id, WORKER, JobStatus.SUCCEEDED, null, 0, stdout, stderr, false, 12L, Instant.now()))
                .isEqualTo(1);
    }

    private void piece(UUID id, long seq, Kind kind, String text) {
        kafka.send(Topics.JOB_OUTPUT, id.toString(), json.writeValueAsString(new JobOutputMessage(id, seq, kind, text)));
    }

    private void end(UUID id) {
        kafka.send(Topics.JOB_OUTPUT, id.toString(), json.writeValueAsString(JobOutputMessage.end(id)));
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private Watcher watch(UUID id) throws Exception {
        return new Watcher(id, null);
    }

    private Watcher watch(UUID id, String lastEventId) throws Exception {
        return new Watcher(id, lastEventId);
    }

    /** One event as it came over the wire. The id is null when the event had none. */
    private record Event(String id, String name, String data) {

        /** Not a real event: stands for the server closing the connection. */
        static final Event CLOSED = new Event(null, "(connection closed)", null);
    }

    /** A client connected to a job's stream. Reads the events in the background. */
    private final class Watcher implements AutoCloseable {

        final int status;
        final String contentType;
        final AtomicInteger keepAlives = new AtomicInteger();

        private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
        private final Stream<String> lines;

        Watcher(UUID id, String lastEventId) throws Exception {
            HttpRequest.Builder request =
                    HttpRequest.newBuilder(uri("/api/v1/jobs/" + id + "/stream")).header("Accept", "text/event-stream");
            if (lastEventId != null) {
                request.header("Last-Event-ID", lastEventId);
            }
            // Returns as soon as the response headers are in. The body is read line by line as it comes.
            HttpResponse<Stream<String>> response = http.send(request.build(), HttpResponse.BodyHandlers.ofLines());
            status = response.statusCode();
            contentType = response.headers().firstValue("Content-Type").orElse(null);
            lines = response.body();
            Thread.ofVirtual().start(this::read);
        }

        /** The next event, or {@link Event#CLOSED}. Fails the test if neither comes in time. */
        Event next() throws InterruptedException {
            Event event = events.poll(15, TimeUnit.SECONDS);
            assertThat(event).as("an event within 15 seconds").isNotNull();
            return event;
        }

        /** An event is a few "field:value" lines followed by an empty line. */
        private void read() {
            String id = null;
            String name = null;
            StringBuilder data = null;
            try {
                for (String line : (Iterable<String>) lines::iterator) {
                    if (line.isEmpty()) {
                        if (name != null || data != null) {
                            events.add(new Event(id, name, data == null ? null : data.toString()));
                        }
                        id = null;
                        name = null;
                        data = null;
                    } else if (line.startsWith(":")) {
                        keepAlives.incrementAndGet();
                    } else {
                        int colon = line.indexOf(':');
                        String field = line.substring(0, colon);
                        String value = line.substring(colon + 1).stripLeading();
                        switch (field) {
                            case "id" -> id = value;
                            case "event" -> name = value;
                            case "data" -> data = (data == null ? new StringBuilder() : data.append('\n')).append(value);
                            default -> throw new IllegalStateException("Unexpected line in the stream: " + line);
                        }
                    }
                }
            } catch (UncheckedIOException e) {
                // The test closed the connection.
            }
            events.add(Event.CLOSED);
        }

        @Override
        public void close() throws IOException {
            lines.close();
        }
    }
}
