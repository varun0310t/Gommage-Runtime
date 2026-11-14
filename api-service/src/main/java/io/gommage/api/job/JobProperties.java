package io.gommage.api.job;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The gommage.jobs settings in application.yaml: what a job may ask for, and how many run at once.
 * The languages a job can use are part of the sandbox settings, gommage.sandbox.languages.
 */
@ConfigurationProperties("gommage.jobs")
public record JobProperties(int maxConcurrent, int maxCodeBytes, Limits defaultLimits, Limits maxLimits) {

    public record Limits(int cpuMillicores, int memoryMb, int timeoutSec) {
    }
}
