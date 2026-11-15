package io.gommage.api.job;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** The gommage.jobs settings in application.yaml: what a job may ask for. */
@ConfigurationProperties("gommage.jobs")
public record JobProperties(Set<String> languages, int maxCodeBytes, Limits defaultLimits, Limits maxLimits) {

    public record Limits(int cpuMillicores, int memoryMb, int timeoutSec) {
    }
}
