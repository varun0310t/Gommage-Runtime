package io.gommage.api.stream;

/** The data of a stdout or stderr event on a stream: one piece of the job's output. */
record OutputEvent(String text) {
}
