package io.gommage.api.session;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/** @param size one of gommage.sessions.sizes. The default size if left out. */
public record CreateSessionRequest(@NotBlank String environment, String size, @Valid Limits limits) {

    /** A missing field takes the server default. */
    public record Limits(@Positive Integer idleTimeoutSec, @Positive Integer maxLifetimeSec) {
    }
}
