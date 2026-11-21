package io.gommage.api.session;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/**
 * The body of POST /api/v1/sessions/{id}/exec.
 *
 * @param language an exec language of the session's environment, such as "python" or "shell"
 * @param code runs in the session's /workspace folder, where the files of earlier execs are
 * @param stdin optional text the code can read from standard input
 * @param timeoutSec optional. A missing one takes the server default.
 */
public record SessionExecRequest(
        @NotBlank String language, @NotBlank String code, String stdin, @Positive Integer timeoutSec) {
}
