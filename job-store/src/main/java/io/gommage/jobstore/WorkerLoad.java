package io.gommage.jobstore;

/** A live worker that has room for another session, and how busy it is. */
public interface WorkerLoad {

    String getId();

    String getBaseUrl();

    /** How many sessions the worker holds or is starting now. */
    long getLiveSessions();
}
