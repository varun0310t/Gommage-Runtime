package io.gommage.jobstore;

import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * Makes the jobs, workers and sessions tables available to a Spring application. A service imports
 * this class with {@code @Import(JobStoreConfiguration.class)} and gets {@link JobRepository},
 * {@link WorkerRepository} and {@link SessionRepository} beans. It is needed because Spring Boot
 * only looks for entities and repositories in the service's own package.
 *
 * <p>The Flyway migrations in this module run when the service starts. Both services carry them,
 * so whichever starts first creates or updates the tables; Flyway takes a lock while it does.
 */
@Configuration(proxyBeanMethods = false)
@EntityScan(basePackageClasses = Job.class)
@EnableJpaRepositories(basePackageClasses = JobRepository.class)
public class JobStoreConfiguration {
}
