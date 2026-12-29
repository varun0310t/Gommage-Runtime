package io.gommage.jobstore;

/** What it takes to call a worker's internal port. */
public interface WorkerAccess {

    String getId();

    /** Such as http://127.0.0.1:8081. */
    String getBaseUrl();

    String getAccessKey();
}
