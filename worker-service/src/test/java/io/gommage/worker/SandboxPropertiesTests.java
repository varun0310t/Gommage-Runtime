package io.gommage.worker;

import static org.assertj.core.api.Assertions.assertThat;

import io.gommage.sandbox.SandboxProperties;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

    @Test
    void theShippedWorkerGivesAllowlistAccessButNotThePublicInternet() {
        runner.run(context -> {
            SandboxProperties.Egress egress = context.getBean(SandboxProperties.class).egress();
            assertThat(egress.enabled()).isTrue();
            assertThat(egress.allowPublic()).isFalse();
            assertThat(egress.subnetPool()).isEqualTo("10.250.0.0/16");
            assertThat(egress.subnetPrefix()).isEqualTo(28);
            assertThat(egress.maxConnections()).isEqualTo(32);
            assertThat(egress.deny()).isEmpty();
        });
    }

    @Test
    void egressCanBeTurnedOff() {
        runner.withPropertyValues("gommage.sandbox.egress.enabled=false")
                .run(context -> assertThat(context.getBean(SandboxProperties.class).egress().enabled()).isFalse());
    }

    @Test
    void everyEnvironmentTheApiShipsHasAnImageHere() {
        runner.run(context -> assertThat(context.getBean(SandboxProperties.class).sessions().environments())
                .containsOnlyKeys("python", "python-pip"));
    }

    @Test
    void theEgressSettingsCanBeChanged() {
        runner.withPropertyValues(
                        "gommage.sandbox.egress.enabled=true",
                        "gommage.sandbox.egress.allow-public=true",
                        "gommage.sandbox.egress.subnet-pool=10.99.0.0/20",
                        "gommage.sandbox.egress.subnet-prefix=27",
                        "gommage.sandbox.egress.deny[0]=203.0.113.7",
                        "gommage.sandbox.egress.deny[1]=2001:db8::/32")
                .run(context -> {
                    SandboxProperties.Egress egress = context.getBean(SandboxProperties.class).egress();
                    assertThat(egress.enabled()).isTrue();
                    assertThat(egress.allowPublic()).isTrue();
                    assertThat(egress.subnetPool()).isEqualTo("10.99.0.0/20");
                    assertThat(egress.subnetPrefix()).isEqualTo(27);
                    assertThat(egress.deny()).containsExactly("203.0.113.7", "2001:db8::/32");
                });
    }

    /** Several settings are split at ';'. */
    @ParameterizedTest
    @ValueSource(strings = {
        "subnet-pool=10.250.0.0",
        "subnet-pool=10.250.0.1/16",
        "subnet-pool=fd00::/64",
        "subnet-prefix=30",
        "subnet-prefix=23",
        "subnet-pool=10.250.0.0/26;subnet-prefix=24",
        "deny[0]=example.com",
        "deny[0]=10.0.0.0/33",
        "proxy-port=80",
        "proxy-memory-mb=8",
        "max-connections=0",
    })
    void anEgressSettingThatBreaksItsRuleStopsTheApplicationFromStarting(String settings) {
        String[] values = Arrays.stream(settings.split(";"))
                .map(setting -> "gommage.sandbox.egress." + setting)
                .toArray(String[]::new);
        runner.withPropertyValues(values).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("gommage.sandbox.egress");
        });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(SandboxProperties.class)
    static class Config {
    }
}
