package io.gommage.worker;

import static org.assertj.core.api.Assertions.assertThat;

import io.gommage.sandbox.SandboxProperties;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;

/** Loads the worker's application.yaml without starting Kafka, the database or Docker. */
class SandboxPropertiesTests {

    // The first initializer hides the machine's environment variables from these tests, so a
    // GOMMAGE_JOBS_DIR set on the machine running them cannot change the result.
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> context.getEnvironment()
                    .getPropertySources()
                    .remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME))
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Config.class);

    @Test
    void jobsDirDefaultsToAFolderUnderTheHomeDirectory() {
        runner.run(context -> assertThat(context.getBean(SandboxProperties.class).jobsDir())
                .isEqualTo(Path.of(System.getProperty("user.home"), ".gommage", "jobs")));
    }

    @Test
    void jobsDirCanBeOverridden() {
        runner.withPropertyValues("gommage.sandbox.jobs-dir=/var/sandbox/jobs")
                .run(context -> assertThat(context.getBean(SandboxProperties.class).jobsDir())
                        .isEqualTo(Path.of("/var/sandbox/jobs")));
    }

    @Test
    void aRelativeJobsDirStopsTheApplicationFromStarting() {
        runner.withPropertyValues("gommage.sandbox.jobs-dir=sandbox/jobs")
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SandboxProperties.class)
    static class Config {
    }
}
