package io.gommage.common.session;

/**
 * @param stdin null for none
 * @param timeoutSec at least 1
 */
public record ExecRequest(String language, String code, String stdin, int timeoutSec) {
}
