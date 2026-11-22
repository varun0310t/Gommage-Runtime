package io.gommage.sandbox;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The gommage.sandbox settings in application.yaml.
 *
 * @param jobsDir the folder on the host that holds one sub-folder of code per job, at
 *     jobs/&lt;worker id&gt;/&lt;job id&gt;, and one per session, at sessions/&lt;worker id&gt;/&lt;session id&gt;.
 *     Docker mounts those sub-folders into the containers, so the path must be absolute.
 * @param dockerHost the Docker daemon to use, such as unix:///var/run/docker.sock. When not set,
 *     the DOCKER_HOST variable or the current Docker context decides, as for the docker command.
 * @param languages the languages jobs can be written in, by name
 * @param outputLimitBytes how much of stdout, and of stderr, is kept. The rest is thrown away.
 * @param pidsLimit how many processes and threads a job may have. Stops fork bombs.
 * @param tmpfsMb size of /tmp, the only place a job can write
 * @param openFilesLimit how many files a job may have open at once
 * @param sessions how sessions are run. Process, file and /tmp limits are the same as for jobs.
 */
@ConfigurationProperties("gommage.sandbox")
public record SandboxProperties(
        Path jobsDir,
        String dockerHost,
        Map<String, Language> languages,
        @DefaultValue("1048576") int outputLimitBytes,
        @DefaultValue("64") int pidsLimit,
        @DefaultValue("64") int tmpfsMb,
        @DefaultValue("256") int openFilesLimit,
        @DefaultValue Sessions sessions) {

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

    /**
     * The gommage.sandbox.sessions settings.
     *
     * @param environments what a session can be started as, by name. Each one is an image and the
     *     kinds of exec it can run.
     * @param workspaceMb size of /workspace, the folder in a session where files carry over from one
     *     exec to the next. It is held in memory and counts against the session's memory limit.
     */
    public record Sessions(Map<String, Environment> environments, @DefaultValue("64") int workspaceMb) {

        public Sessions {
            environments = environments == null ? Map.of() : Map.copyOf(environments);
        }
    }

    /**
     * One kind of session.
     *
     * @param image the Docker image, which must already exist on the host. It needs sh, sleep and
     *     timeout.
     * @param execKinds the kinds of exec a session of this environment can run, by name, such as
     *     "python" and "shell"
     */
    public record Environment(String image, Map<String, ExecKind> execKinds) {

        public Environment {
            execKinds = execKinds == null ? Map.of() : Map.copyOf(execKinds);
        }
    }

    /**
     * How to run one kind of exec.
     *
     * @param extension the file extension the code is saved with, such as py
     * @param command the command that runs the code. The path of the code file is added as its
     *     last argument, so [python] runs "python /exec/&lt;exec id&gt;.py".
     */
    public record ExecKind(String extension, List<String> command) {
    }
}
