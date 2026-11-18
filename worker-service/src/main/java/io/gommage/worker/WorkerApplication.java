package io.gommage.worker;

import io.gommage.jobstore.JobStoreConfiguration;
import io.gommage.sandbox.SandboxConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * A worker. It takes job ids from Kafka, runs each job in a sandbox container and writes the
 * result to PostgreSQL. It also has an internal HTTP port, which only the API calls, and a row in
 * the workers table that tells the API where that port is. Clients only ever talk to the API.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@Import({JobStoreConfiguration.class, SandboxConfiguration.class})
public class WorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(WorkerApplication.class, args);
    }

    /** This worker's id as a bean of its own, so annotations can refer to it as #{@workerId}. */
    @Bean
    String workerId(WorkerProperties properties) {
        return properties.id();
    }
}
