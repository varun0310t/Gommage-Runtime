package io.gommage.jobstore;

import java.util.UUID;

public interface LostJob {

    UUID getId();

    String getWorkerId();
}
