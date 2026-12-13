package io.gommage.sandbox;

import java.util.UUID;

/**
 * @param execId names the files the code and stdin are written to
 * @param kind such as "python" or "shell"
 * @param stdin null for none
 */
public record ExecSpec(UUID execId, String kind, String code, String stdin, int timeoutSec) {
}
