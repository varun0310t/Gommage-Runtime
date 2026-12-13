package io.gommage.api.session;

import java.io.IOException;
import java.io.InputStream;

/** Takes a file downloaded from a session while the worker's answer is still open. */
@FunctionalInterface
public interface FileReceiver<T> {

    /**
     * @param size -1 if the worker did not say
     * @throws IOException the download then fails as if the worker could not be reached. A receiver
     *     that has already passed part of the file on cannot answer with an error any more, so it
     *     should handle the failure itself.
     */
    T receive(long size, InputStream content) throws IOException;
}
