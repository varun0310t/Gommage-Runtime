package io.gommage.api;

import io.gommage.jobstore.JobStoreConfiguration;
import java.util.UUID;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The REST API. It accepts jobs, stores them, hands them to the workers through Kafka and answers
 * questions about them. It also places sessions on workers and passes their execs on to them over
 * the workers' internal HTTP port. It never runs code and never talks to Docker.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@Import(JobStoreConfiguration.class)
public class ApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
    }

    /**
     * A name for this running instance, new at every start. As a bean of its own, so annotations
     * can refer to it as #{@apiInstanceId}.
     */
    @Bean
    String apiInstanceId() {
        return UUID.randomUUID().toString();
    }
}
