package io.gommage.api.session;

import java.io.InputStream;

/**
 * Takes a file downloaded from a session while the worker's answer is still open. It must not
 * throw: by the time a read fails, part of the file may already have gone to the client.
 */
@FunctionalInterface
public interface FileReceiver {

    /** @param size the file's size in bytes, or -1 if the worker did not say */
    void receive(long size, InputStream content);
}
