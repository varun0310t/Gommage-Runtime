package io.gommage.sandbox;

import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Receives a container's output as Docker sends it and keeps stdout and stderr apart. Each stream
 * is kept up to the limit; anything after that is dropped, so a job that prints without end
 * cannot use up the memory of the process running it.
 */
final class OutputCollector extends ResultCallback.Adapter<Frame> {

    private final int limitBytes;
    private final ByteArrayOutputStream stdout = new ByteArrayOutputStream();
    private final ByteArrayOutputStream stderr = new ByteArrayOutputStream();
    private boolean truncated;

    OutputCollector(int limitBytes) {
        this.limitBytes = limitBytes;
    }

    @Override
    public synchronized void onNext(Frame frame) {
        byte[] payload = frame.getPayload();
        if (payload == null) {
            return;
        }
        ByteArrayOutputStream target = frame.getStreamType() == StreamType.STDERR ? stderr : stdout;
        int room = limitBytes - target.size();
        if (payload.length > room) {
            truncated = true;
        }
        if (room > 0) {
            target.write(payload, 0, Math.min(room, payload.length));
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
