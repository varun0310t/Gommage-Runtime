package io.gommage.sandbox;

import java.util.Set;
import java.util.UUID;

/** An interface so a stronger sandbox, such as gVisor or Firecracker, can replace Docker later. */
public interface SandboxRunner {

    /**
     * Whatever happens, no container and no files of the job are left behind.
     *
     * @throws SandboxException only for a fault in the sandbox. Code that fails, runs too long or
     *     uses too much memory is a normal result.
     */
    default SandboxResult run(JobSpec spec) throws SandboxException {
        return run(spec, OutputListener.NONE);
    }

    /** By the time it returns, the listener has been given everything that is in the result. */
    SandboxResult run(JobSpec spec, OutputListener listener) throws SandboxException;

    /**
     * Its {@link #run} call then returns CANCELLED.
     *
     * @return false if this runner is not running the job
     */
    boolean kill(UUID jobId);

    /**
     * For a worker starting up after a crash, before it runs any job: all its job containers and
     * folders are leftovers.
     *
     * @return the ids of the jobs whose containers were removed
     */
    Set<UUID> removeLeftovers(String workerId);
}
