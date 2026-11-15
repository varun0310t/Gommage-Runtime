package io.gommage.jobstore;

import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * Makes the job table available to a Spring application. A service imports this class with
 * {@code @Import(JobStoreConfiguration.class)} and gets a {@link JobRepository} bean. It is needed
 * because Spring Boot only looks for entities and repositories in the service's own package.
 *
 * <p>The Flyway migrations in this module run when the service starts. Both services carry them,
 * so whichever starts first creates or updates the table; Flyway takes a lock while it does.
 */
@Configuration(proxyBeanMethods = false)
@EntityScan(basePackageClasses = Job.class)
@EnableJpaRepositories(basePackageClasses = JobRepository.class)
public class JobStoreConfiguration {
}
