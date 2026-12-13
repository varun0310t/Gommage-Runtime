package io.gommage.jobstore;

import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * Imported by each service, because Spring Boot only looks for entities and repositories in the
 * service's own package.
 *
 * <p>Both services carry this module's Flyway migrations, so whichever starts first updates the
 * tables. Flyway takes a lock while it does.
 */
@Configuration(proxyBeanMethods = false)
@EntityScan(basePackageClasses = Job.class)
@EnableJpaRepositories(basePackageClasses = JobRepository.class)
public class JobStoreConfiguration {
}
