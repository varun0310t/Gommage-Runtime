package io.gommage.sandbox;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The gommage.sandbox settings in application.yaml.
 *
 * @param jobsDir the folder on the host that holds one sub-folder of code per job. Docker mounts
 *     those sub-folders into the job containers, so the path must be absolute.
 * @param dockerHost the Docker daemon to use, such as unix:///var/run/docker.sock. When not set,
 *     the DOCKER_HOST variable or the current Docker context decides, as for the docker command.
 * @param languages the languages jobs can be written in, by name
 * @param outputLimitBytes how much of stdout, and of stderr, is kept. The rest is thrown away.
 * @param pidsLimit how many processes and threads a job may have. Stops fork bombs.
 * @param tmpfsMb size of /tmp, the only place a job can write
 * @param openFilesLimit how many files a job may have open at once
 */
@ConfigurationProperties("gommage.sandbox")
public record SandboxProperties(
        Path jobsDir,
        String dockerHost,
        Map<String, Language> languages,
        @DefaultValue("1048576") int outputLimitBytes,
        @DefaultValue("64") int pidsLimit,
        @DefaultValue("64") int tmpfsMb,
        @DefaultValue("256") int openFilesLimit) {

    public SandboxProperties {
        if (jobsDir == null || !jobsDir.isAbsolute()) {
            throw new IllegalArgumentException(
                    "gommage.sandbox.jobs-dir must be an absolute path, but was: " + jobsDir);
        }
        languages = languages == null ? Map.of() : Map.copyOf(languages);
    }

    /**
     * How to run code in one language.
     *
     * @param image the Docker image, which must already exist on the host
     * @param file the name the job's code is saved under in the job folder, such as main.py
     * @param command the command to run in the container. The job folder is mounted at /job and
     *     holds the code file and a file named stdin.
     */
    public record Language(String image, String file, List<String> command) {
    }
}
