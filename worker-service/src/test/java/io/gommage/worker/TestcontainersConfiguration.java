package io.gommage.worker;

import java.time.Duration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** For any test that starts the application. */
@TestConfiguration(proxyBeanMethods = false)
@Import(TestAccount.class)
public class TestcontainersConfiguration {

    // Same versions as docker-compose.yml.

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:18");
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        // Now and then this image crashes when it starts. Then the test gets another container.
        return new KafkaContainer("apache/kafka-native:4.2.1")
                .withStartupTimeout(Duration.ofSeconds(20))
                .withStartupAttempts(3);
    }
}
