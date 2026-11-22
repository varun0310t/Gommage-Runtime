package io.gommage.jobstore;

import java.util.UUID;

/** A RUNNING job whose worker counts as gone, and that worker. */
public interface LostJob {

    UUID getId();

    String getWorkerId();
}
