package io.gommage.jobstore;

public interface WorkerLoad extends WorkerAccess {

    /** Including the ones still STARTING. */
    long getLiveSessions();

    /** The memory and /workspace of its live sessions, the STARTING ones too. */
    long getUsedMemoryMb();
}
