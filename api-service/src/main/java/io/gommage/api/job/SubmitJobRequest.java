package io.gommage.api.job;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

public record SubmitJobRequest(
        @NotBlank String language,
        @NotBlank String code,
        String stdin,
        @Valid Limits limits) {

    /** A missing field takes the server default. cpuMillicores is in thousandths of a core. */
    public record Limits(
            @Positive Integer cpuMillicores,
            @Positive Integer memoryMb,
            @Positive Integer timeoutSec) {
    }
}
