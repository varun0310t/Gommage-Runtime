package io.gommage.api.session;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

public record CreateSessionRequest(@NotBlank String environment, @Valid Limits limits) {

    /**
     * A missing field takes the server default. cpuMillicores is in thousandths of a core;
     * memoryMb also holds the files in /workspace.
     */
    public record Limits(
            @Positive Integer cpuMillicores,
            @Positive Integer memoryMb,
            @Positive Integer idleTimeoutSec,
            @Positive Integer maxLifetimeSec) {
    }
}
