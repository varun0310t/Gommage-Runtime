package io.gommage.sandbox;

import java.util.UUID;

/**
 * One command to run inside a session.
 *
 * @param execId names the files the code and stdin are written to
 * @param kind the name of an exec kind of the session's environment, such as "python" or "shell"
 * @param stdin text the code can read from standard input; null means none
 */
public record ExecSpec(UUID execId, String kind, String code, String stdin, int timeoutSec) {
}
