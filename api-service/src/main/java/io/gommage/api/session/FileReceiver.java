package io.gommage.api.session;

import java.io.IOException;
import java.io.InputStream;

/**
 * Takes a file downloaded from a session while the worker's answer is still open.
 *
 * @param <T> what it makes of the file
 */
@FunctionalInterface
public interface FileReceiver<T> {

    /**
     * @param size the file's size in bytes, or -1 if the worker did not say
     * @throws IOException if reading the file fails. The download then fails as a worker that
     *     could not be reached does. A receiver that has already passed part of the file on cannot
     *     answer with an error any more, and should handle the failure itself.
     */
    T receive(long size, InputStream content) throws IOException;
}
