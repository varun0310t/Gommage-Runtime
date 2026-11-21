package io.gommage.api.session;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/** The body of POST /api/v1/sessions. */
public record CreateSessionRequest(@NotBlank String environment, @Valid Limits limits) {

    /**
     * Every field is optional. A missing one takes the server default. cpuMillicores is a CPU limit
     * in thousandths of one core; memoryMb also holds the files in /workspace.
     */
    public record Limits(
            @Positive Integer cpuMillicores,
            @Positive Integer memoryMb,
            @Positive Integer idleTimeoutSec,
            @Positive Integer maxLifetimeSec) {
    }
}
