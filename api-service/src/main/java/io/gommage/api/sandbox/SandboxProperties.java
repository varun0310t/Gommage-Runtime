package io.gommage.api.sandbox;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The gommage.sandbox settings in application.yaml.
 *
 * @param jobsDir the folder on the host that holds one sub-folder of code per job. Docker mounts
 *     those sub-folders into the job containers, so the path must be absolute.
 */
@ConfigurationProperties("gommage.sandbox")
public record SandboxProperties(Path jobsDir) {

    public SandboxProperties {
        if (jobsDir == null || !jobsDir.isAbsolute()) {
            throw new IllegalArgumentException(
                    "gommage.sandbox.jobs-dir must be an absolute path, but was: " + jobsDir);
        }
    }
}
