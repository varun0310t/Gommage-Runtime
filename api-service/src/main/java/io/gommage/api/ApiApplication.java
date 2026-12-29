package io.gommage.api;

import io.gommage.api.auth.KeyCommands;
import io.gommage.jobstore.JobStoreConfiguration;
import java.util.UUID;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Never runs code and never talks to Docker: the workers do that. */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@Import(JobStoreConfiguration.class)
public class ApiApplication {

    public static void main(String[] args) {
        if (KeyCommands.isCommand(args)) {
            System.exit(KeyCommands.run(args));
        }
        SpringApplication.run(ApiApplication.class, args);
    }

    /** New at every start. A bean, so annotations can refer to it as #{@apiInstanceId}. */
    @Bean
    String apiInstanceId() {
        return UUID.randomUUID().toString();
    }
}
