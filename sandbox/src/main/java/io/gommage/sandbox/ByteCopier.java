package io.gommage.sandbox;

import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * For reading a file out of a session, so unlike {@link OutputCollector} it has no size limit and
 * does not decode text. Once writing fails, such as when the client has gone away, the rest is
 * read and dropped, so the exec can still end.
 */
final class ByteCopier extends ResultCallback.Adapter<Frame> {

    private static final int STDERR_LIMIT_BYTES = 4096;

    private final OutputStream target;
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    private long copied;
    private IOException writeFailure;

    private final CountDownLatch ended = new CountDownLatch(1);

    ByteCopier(OutputStream target) {
        this.target = target;
    }

    @Override
    public synchronized void onNext(Frame frame) {
        byte[] payload = frame.getPayload();
        if (payload == null) {
            return;
        }
        if (frame.getStreamType() == StreamType.STDERR) {
            stderr.write(payload, 0, Math.min(payload.length, STDERR_LIMIT_BYTES - stderr.size()));
            return;
        }
        if (writeFailure != null) {
            return;
        }
        try {
            target.write(payload);
            copied += payload.length;
        } catch (IOException e) {
            writeFailure = e;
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

    boolean awaitEnd(long timeout, TimeUnit unit) throws InterruptedException {
        return ended.await(timeout, unit);
    }

    synchronized long copied() {
        return copied;
    }

    synchronized IOException writeFailure() {
        return writeFailure;
    }

    synchronized String stderr() {
        return stderr.toString(StandardCharsets.UTF_8);
    }
}
