package io.gommage.worker;

import io.gommage.common.messaging.JobOutputMessage;
import io.gommage.common.messaging.JobOutputMessage.Kind;
import io.gommage.common.messaging.Topics;
import io.gommage.sandbox.OutputListener;
import io.gommage.sandbox.StdStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * A job can print thousands of tiny pieces a second, so output is sent in batches: every 100 ms,
 * or sooner once 8 KB are waiting.
 *
 * <p>An extra on top of the result, which goes to the database whatever happens here. If Kafka
 * cannot be reached, only the live output stops.
 */
@Component
public class OutputPublisher implements DisposableBean {

    /** Also the amount of waiting text that triggers a send. */
    static final int MAX_PIECE_CHARS = 8 * 1024;

    private static final Duration FLUSH_EVERY = Duration.ofMillis(100);

    private static final Logger log = LoggerFactory.getLogger(OutputPublisher.class);

    /** The future fails if the message is lost. */
    interface Sender {
        CompletableFuture<?> send(JobOutputMessage message);
    }

    private final Sender sender;

    private final Set<JobOutput> open = ConcurrentHashMap.newKeySet();

    /** So the threads reading from Docker never wait for Kafka. */
    private final ScheduledExecutorService flusher = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "output-flusher");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    public OutputPublisher(KafkaTemplate<String, String> kafka, JsonMapper json) {
        // The job id is the key, so all messages of one job stay in order on one partition.
        this(
                message -> kafka.send(Topics.JOB_OUTPUT, message.jobId().toString(), json.writeValueAsString(message)),
                FLUSH_EVERY);
    }

    OutputPublisher(Sender sender, Duration flushEvery) {
        this.sender = sender;
        flusher.scheduleWithFixedDelay(this::flushAll, flushEvery.toMillis(), flushEvery.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Close what this returns when the job has ended. */
    public JobOutput open(UUID jobId) {
        JobOutput output = new JobOutput(jobId);
        open.add(output);
        return output;
    }

    /** Call it after the final status is in the database: the API looks it up when this arrives. */
    public void publishEnd(UUID jobId) {
        try {
            sender.send(JobOutputMessage.end(jobId)).whenComplete((sent, failure) -> {
                if (failure != null) {
                    log.warn("Could not announce the end of job {}. The API notices by itself a little later.", jobId, failure);
                }
            });
        } catch (RuntimeException e) {
            log.warn("Could not announce the end of job {}. The API notices by itself a little later.", jobId, e);
        }
    }

    private void flushAll() {
        for (JobOutput output : open) {
            try {
                output.flush();
            } catch (RuntimeException e) {
                // Must not escape: an exception here would stop the timer for every job.
                log.warn("Could not send output of job {}", output.jobId, e);
            }
        }
    }

    @Override
    public void destroy() {
        flusher.shutdownNow();
    }

    /** Never between the two halves of one character. */
    static List<String> split(CharSequence text) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + MAX_PIECE_CHARS, text.length());
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            parts.add(text.subSequence(start, end).toString());
            start = end;
        }
        return parts;
    }

    public final class JobOutput implements OutputListener, AutoCloseable {

        private final UUID jobId;
        private final Map<StdStream, Utf8Decoder> decoders = new EnumMap<>(StdStream.class);

        // The four fields below are guarded by "this". That lock is only ever held for a moment.
        private final List<Run> waiting = new ArrayList<>();

        private int waitingChars;
        private boolean flushRequested;
        private boolean closed;

        /** Held while sending, so two flushes cannot mix up the order of their messages. */
        private final Object sendLock = new Object();

        /** Guarded by sendLock. */
        private long seq;

        private volatile boolean failed;

        private JobOutput(UUID jobId) {
            this.jobId = jobId;
            for (StdStream stream : StdStream.values()) {
                decoders.put(stream, new Utf8Decoder());
            }
        }

        /** On the sandbox's thread, so it only stores the piece. */
        @Override
        public synchronized void onOutput(StdStream stream, byte[] data) {
            if (closed) {
                return;
            }
            append(stream, decoders.get(stream).decode(data, false));
            if (waitingChars >= MAX_PIECE_CHARS && !flushRequested) {
                flushRequested = true;
                try {
                    flusher.execute(this::flush);
                } catch (RejectedExecutionException e) {
                    // The worker is shutting down. close() sends what is waiting.
                }
            }
        }

        /** Keeps stdout and stderr in the order they came in. */
        private void append(StdStream stream, String text) {
            if (text.isEmpty()) {
                return;
            }
            if (!waiting.isEmpty() && waiting.getLast().stream == stream) {
                waiting.getLast().text.append(text);
            } else {
                waiting.add(new Run(stream, new StringBuilder(text)));
            }
            waitingChars += text.length();
        }

        void flush() {
            synchronized (sendLock) {
                List<Run> runs;
                synchronized (this) {
                    runs = List.copyOf(waiting);
                    waiting.clear();
                    waitingChars = 0;
                    flushRequested = false;
                }
                for (Run run : runs) {
                    Kind kind = run.stream == StdStream.STDERR ? Kind.STDERR : Kind.STDOUT;
                    for (String part : split(run.text)) {
                        send(kind, part);
                    }
                }
            }
        }

        /** Call with sendLock held. */
        private void send(Kind kind, String text) {
            if (failed) {
                return;
            }
            try {
                sender.send(new JobOutputMessage(jobId, ++seq, kind, text)).whenComplete((sent, failure) -> {
                    if (failure != null) {
                        stopAfter(failure);
                    }
                });
            } catch (RuntimeException e) {
                stopAfter(e);
            }
        }

        /**
         * After a piece is lost, the rest is not sent either: output with a hole in it would be
         * misleading. The client still gets the complete output once the job has ended.
         */
        private void stopAfter(Throwable failure) {
            if (!failed) {
                failed = true;
                log.warn("Live output of job {} stops here, a piece could not be sent. The result is not affected.", jobId, failure);
            }
        }

        /** Output that arrives after this is ignored. */
        @Override
        public void close() {
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
                for (StdStream stream : StdStream.values()) {
                    // Bytes of a character that never got its remaining bytes.
                    append(stream, decoders.get(stream).decode(new byte[0], true));
                }
            }
            flush();
            open.remove(this);
        }
    }

    private record Run(StdStream stream, StringBuilder text) {
    }

    /**
     * A piece can end in the middle of a character; those bytes are kept for the next piece. Bytes
     * that are not valid UTF-8 become the replacement character, as in the stored result.
     */
    private static final class Utf8Decoder {

        private final CharsetDecoder decoder = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);

        private byte[] unfinished = new byte[0];

        String decode(byte[] data, boolean last) {
            ByteBuffer in = ByteBuffer.allocate(unfinished.length + data.length).put(unfinished).put(data).flip();
            // UTF-8 never yields more characters than it has bytes. One spare for a replacement at the end.
            CharBuffer out = CharBuffer.allocate(in.remaining() + 1);
            decoder.decode(in, out, last);
            if (last) {
                decoder.flush(out);
            }
            unfinished = new byte[in.remaining()];
            in.get(unfinished);
            return out.flip().toString();
        }
    }
}
