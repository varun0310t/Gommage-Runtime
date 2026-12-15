package io.gommage.jobstore;

public interface WorkerLoad {

    String getId();

    String getBaseUrl();

    /** Including the ones still STARTING. */
    long getLiveSessions();

    /** The memory and /workspace of its live sessions, the STARTING ones too. */
    long getUsedMemoryMb();
}
