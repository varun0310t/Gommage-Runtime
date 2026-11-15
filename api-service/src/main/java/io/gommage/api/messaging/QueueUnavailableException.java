package io.gommage.api.messaging;

/** A message could not be handed to Kafka, for example because the broker is down. */
public class QueueUnavailableException extends RuntimeException {

    public QueueUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
