package io.gommage.api;

import io.gommage.jobstore.JobStoreConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Import;

/**
 * The REST API. It accepts jobs, stores them, hands them to the workers through Kafka and answers
 * questions about them. It never runs code and never talks to Docker.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@Import(JobStoreConfiguration.class)
public class ApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
    }
}
