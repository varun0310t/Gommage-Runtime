package io.gommage.worker.session;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** Passes on the first max bytes written to it and drops the rest. */
final class CappedOutputStream extends FilterOutputStream {

    private long left;

    CappedOutputStream(OutputStream out, long max) {
        super(out);
        this.left = max;
    }

    @Override
    public void write(int b) throws IOException {
        if (left > 0) {
            out.write(b);
            left--;
        }
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
        int n = (int) Math.min(len, left);
        if (n > 0) {
            out.write(b, off, n);
            left -= n;
        }
    }
}
