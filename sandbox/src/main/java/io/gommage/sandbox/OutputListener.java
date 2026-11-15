package io.gommage.sandbox;

/**
 * Is told about a job's output while the job is still running, piece by piece, in the order the
 * job wrote it.
 *
 * <p>Called on the thread that reads from the sandbox, so it has to return quickly. It gets only
 * what is also kept for the result: once a stream has reached the output limit, nothing more of
 * that stream is passed on.
 */
@FunctionalInterface
public interface OutputListener {

    /** A listener for callers that only want the result at the end. */
    OutputListener NONE = (stream, data) -> {};

    /**
     * @param data raw bytes as the job wrote them. A piece can end in the middle of a character
     *     that takes several bytes; the rest then comes with the next piece of the same stream.
     */
    void onOutput(StdStream stream, byte[] data);
}
