package io.gommage.sandbox;

import java.util.UUID;

/**
 * Runs one job in an isolated, resource-limited sandbox. Docker is the only implementation for
 * now; the interface is here so a stronger sandbox (gVisor, Firecracker) can replace it later
 * without changes to the callers.
 */
public interface SandboxRunner {

    /**
     * Runs the job and waits for it to end. Whatever happens, nothing of the job is left behind
     * afterwards: no container and no files.
     *
     * @throws SandboxException if the sandbox itself failed. Code that exits with an error, runs
     *     too long or uses too much memory is a normal result, not an exception.
     */
    default SandboxResult run(JobSpec spec) throws SandboxException {
        return run(spec, OutputListener.NONE);
    }

    /**
     * Like {@link #run(JobSpec)}, and also passes the output to the listener while the job is
     * running. By the time this method returns, the listener has been given everything that is
     * in the result.
     */
    SandboxResult run(JobSpec spec, OutputListener listener) throws SandboxException;

    /**
     * Stops a job that this runner is running right now. The {@link #run} call for that job then
     * returns with the outcome CANCELLED.
     *
     * @return true if the job was running here, false if this runner knows nothing of it
     */
    boolean kill(UUID jobId);

    /**
     * Removes whatever a job left behind, for a job whose run was cut short, for example because
     * the process running it was killed. Does nothing if there is nothing to remove.
     */
    void cleanUp(UUID jobId);
}
