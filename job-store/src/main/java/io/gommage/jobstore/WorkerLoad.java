package io.gommage.jobstore;

public interface WorkerLoad {

    String getId();

    String getBaseUrl();

    /** Including the ones still STARTING. */
    long getLiveSessions();
}
