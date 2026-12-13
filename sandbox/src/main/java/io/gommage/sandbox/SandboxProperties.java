package io.gommage.sandbox;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param jobsDir holds jobs/&lt;worker id&gt;/&lt;job id&gt; and sessions/&lt;worker id&gt;/&lt;session id&gt;.
 *     Absolute, because Docker mounts those folders into the containers.
 * @param dockerHost when not set, DOCKER_HOST or the current Docker context decides, as for the
 *     docker command
 * @param outputLimitBytes of stdout, and of stderr; the rest is dropped
 * @param pidsLimit processes and threads, against fork bombs
 * @param tmpfsMb the only place a job can write
 * @param sessions with the same process, open file and /tmp limits as jobs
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
     * @param image must already exist on the host
     * @param file such as main.py
     * @param command run with the job folder at /job, holding the code file and a file named stdin
     */
    public record Language(String image, String file, List<String> command) {
    }

    /** @param workspaceMb held in memory, so it counts against the session's memory limit */
    public record Sessions(Map<String, Environment> environments, @DefaultValue("64") int workspaceMb) {

        public Sessions {
            environments = environments == null ? Map.of() : Map.copyOf(environments);
        }
    }

    /**
     * @param image must already exist on the host, with sh, sleep and timeout, and GNU find, stat
     *     and cp for the file requests
     */
    public record Environment(String image, Map<String, ExecKind> execKinds) {

        public Environment {
            execKinds = execKinds == null ? Map.of() : Map.copyOf(execKinds);
        }
    }

    /** @param command the code file is added as its last argument: [python] runs "python /exec/&lt;exec id&gt;.py" */
    public record ExecKind(String extension, List<String> command) {
    }
}
