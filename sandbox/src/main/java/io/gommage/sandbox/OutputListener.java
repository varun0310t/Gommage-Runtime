package io.gommage.sandbox;

/**
 * Called on the thread that reads from the sandbox, so it has to return quickly. It gets only what
 * is kept for the result: nothing past the output limit.
 */
@FunctionalInterface
public interface OutputListener {

    OutputListener NONE = (stream, data) -> {};

    /** @param data can end partway through a multi-byte character; the rest comes in the next piece */
    void onOutput(StdStream stream, byte[] data);
}
