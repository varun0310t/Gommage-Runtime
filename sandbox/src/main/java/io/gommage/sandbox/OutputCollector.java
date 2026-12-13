package io.gommage.sandbox;

import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Keeps each stream up to the limit, so code that prints without end cannot use up this process's memory. */
final class OutputCollector extends ResultCallback.Adapter<Frame> {

    private static final Logger log = LoggerFactory.getLogger(OutputCollector.class);

    private final int limitBytes;
    private final OutputListener listener;
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    private boolean truncated;

    private final CountDownLatch ended = new CountDownLatch(1);

    OutputCollector(int limitBytes, OutputListener listener) {
        this.limitBytes = limitBytes;
        this.listener = listener;
    }

    @Override
    public synchronized void onNext(Frame frame) {
        byte[] payload = frame.getPayload();
        if (payload == null) {
            return;
        }
        StdStream stream = frame.getStreamType() == StreamType.STDERR ? StdStream.STDERR : StdStream.STDOUT;
        ByteArrayOutputStream target = stream == StdStream.STDERR ? stderr : stdout;
        int room = limitBytes - target.size();
        if (payload.length > room) {
            truncated = true;
        }
        if (room > 0) {
            int kept = Math.min(room, payload.length);
            target.write(payload, 0, kept);
            tellListener(stream, kept == payload.length ? payload : Arrays.copyOf(payload, kept));
        }
    }

    @Override
    public void onComplete() {
        ended.countDown();
        super.onComplete();
    }

    @Override
    public void onError(Throwable throwable) {
        ended.countDown();
        super.onError(throwable);
    }

    /**
     * Unlike {@link #awaitCompletion(long, TimeUnit)}, leaves the stream open when the time runs
     * out. docker-java's own method always closes it, so calling it with a short timeout again and
     * again cuts the output off.
     */
    boolean awaitEnd(long timeout, TimeUnit unit) throws InterruptedException {
        return ended.await(timeout, unit);
    }

    /** Showing the output live is an extra. A listener that fails must not fail the job. */
    private void tellListener(StdStream stream, byte[] data) {
        try {
            listener.onOutput(stream, data);
        } catch (RuntimeException e) {
            log.warn("The output listener failed. The job goes on and its result is not affected.", e);
        }
    }

    synchronized String stdout() {
        return stdout.toString(StandardCharsets.UTF_8);
    }

    synchronized String stderr() {
        return stderr.toString(StandardCharsets.UTF_8);
    }

    synchronized boolean truncated() {
        return truncated;
    }
}
