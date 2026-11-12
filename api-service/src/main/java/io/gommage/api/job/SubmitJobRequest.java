package io.gommage.api.job;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/** The body of POST /api/v1/jobs. */
public record SubmitJobRequest(
        @NotBlank String language,
        @NotBlank String code,
        String stdin,
        @Valid Limits limits) {

    /** Every field is optional. A missing one takes the server default. */
    public record Limits(
            @Positive Integer cpuMillis,
            @Positive Integer memoryMb,
            @Positive Integer timeoutSec) {
    }
}
