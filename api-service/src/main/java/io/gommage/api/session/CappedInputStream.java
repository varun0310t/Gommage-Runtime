package io.gommage.api.session;

import java.io.IOException;
import java.io.InputStream;

/** Reads through to another stream, and fails once more than max bytes have come through. */
final class CappedInputStream extends InputStream {

    private final InputStream in;
    private final long max;
    private long count;

    /** Read by the thread that waits for the upload, after the thread sending it has failed. */
    private volatile boolean overflowed;

    CappedInputStream(InputStream in, long max) {
        this.in = in;
        this.max = max;
    }

    @Override
    public int read() throws IOException {
        int b = in.read();
        if (b >= 0) {
            counted(1);
        }
        return b;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        int n = in.read(b, off, len);
        if (n > 0) {
            counted(n);
        }
        return n;
    }

    @Override
    public void close() throws IOException {
        in.close();
    }

    boolean overflowed() {
        return overflowed;
    }

    private void counted(int n) throws IOException {
        count += n;
        if (count > max) {
            overflowed = true;
            throw new IOException("The stream holds more than " + max + " bytes");
        }
    }
}
