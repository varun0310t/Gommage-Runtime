package io.gommage.worker;

import io.gommage.jobstore.JobStoreConfiguration;
import io.gommage.sandbox.SandboxConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Clients never talk to a worker: only the API calls its internal port. */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@Import({JobStoreConfiguration.class, SandboxConfiguration.class})
public class WorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(WorkerApplication.class, args);
    }

    /** So annotations can refer to it as #{@workerId}. */
    @Bean
    String workerId(WorkerProperties properties) {
        return properties.id();
    }
}
