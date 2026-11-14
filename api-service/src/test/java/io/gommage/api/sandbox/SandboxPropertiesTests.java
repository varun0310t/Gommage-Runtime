package io.gommage.api.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Loads application.yaml without starting the web server or the database. */
class SandboxPropertiesTests {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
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
