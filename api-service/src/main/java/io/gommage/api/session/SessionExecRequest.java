package io.gommage.api.session;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/**
 * @param code runs in /workspace, where the files of earlier execs are
 * @param timeoutSec a missing one takes the server default
 */
public record SessionExecRequest(
        @NotBlank String language, @NotBlank String code, String stdin, @Positive Integer timeoutSec) {
}
