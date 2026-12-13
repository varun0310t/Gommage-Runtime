package io.gommage.api.job;

import java.util.UUID;

public class JobAlreadyFinishedException extends RuntimeException {

    public JobAlreadyFinishedException(UUID id) {
        super("Job " + id + " has already finished");
    }
}
