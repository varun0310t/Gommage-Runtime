package io.gommage.api.job;

import java.util.UUID;

/** A job that already has a final status was asked to be cancelled. */
public class JobAlreadyFinishedException extends RuntimeException {

    public JobAlreadyFinishedException(UUID id) {
        super("Job " + id + " has already finished");
    }
}
