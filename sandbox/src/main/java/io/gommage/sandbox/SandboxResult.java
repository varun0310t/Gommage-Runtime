package io.gommage.sandbox;

/**
 * What happened when a job ran.
 *
 * @param exitCode the exit code of the job's process. 137 when the job was killed.
 * @param outputTruncated true when stdout or stderr was longer than the output limit and was cut
 * @param durationMs how long the container ran
 */
public record SandboxResult(
        Outcome outcome, int exitCode, String stdout, String stderr, boolean outputTruncated, long durationMs) {

    public enum Outcome {
        /** The code ran to the end by itself. The exit code says whether it succeeded. */
        EXITED,
        /** The job was still running at its time limit and was killed. */
        TIMED_OUT,
        /** The job went over its memory limit and the kernel killed it. */
        OOM_KILLED,
        /** The job was stopped by a call to {@link SandboxRunner#kill}. */
        CANCELLED
    }
}
