package io.gommage.sandbox;

/** @param exitCode 137 when killed */
public record SandboxResult(
        Outcome outcome, int exitCode, String stdout, String stderr, boolean outputTruncated, long durationMs) {

    public enum Outcome {
        /** The exit code says whether it succeeded. */
        EXITED,
        TIMED_OUT,
        OOM_KILLED,
        /** By {@link SandboxRunner#kill}. */
        CANCELLED
    }
}
