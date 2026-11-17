package io.gommage.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.zerodep.ZerodepDockerHttpClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Sets up the sandbox for a Spring application. A service that runs jobs imports this class with
 * {@code @Import(SandboxConfiguration.class)} and gets a {@link SandboxRunner} and a
 * {@link SessionSandbox} bean.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SandboxProperties.class)
public class SandboxConfiguration {

    @Bean(destroyMethod = "close")
    DockerClient dockerClient(SandboxProperties properties) {
        DefaultDockerClientConfig.Builder builder = DefaultDockerClientConfig.createDefaultConfigBuilder();
        if (properties.dockerHost() != null && !properties.dockerHost().isBlank()) {
            builder.withDockerHost(properties.dockerHost());
        }
        DockerClientConfig config = builder.build();
        return DockerClientImpl.getInstance(
                config,
                new ZerodepDockerHttpClient.Builder()
                        .dockerHost(config.getDockerHost())
                        .sslConfig(config.getSSLConfig())
                        .build());
    }

    @Bean
    SandboxRunner sandboxRunner(DockerClient dockerClient, SandboxProperties properties) {
        return new DockerSandboxRunner(dockerClient, properties);
    }

    @Bean
    SessionSandbox sessionSandbox(DockerClient dockerClient, SandboxProperties properties) {
        return new DockerSessionSandbox(dockerClient, properties);
    }
}
