package com.buyology.ecommerce.distributor.schema;

import jakarta.persistence.Entity;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Builds every distributor repository against the real entity model with no database. Spring Data parses
 * each derived query and each JPQL {@code @Query} while it does, so a mistyped property or path, which in
 * production would be a start-up failure, fails here in seconds.
 */
class DistributorRepositoriesBootTest {

    private static StandardServiceRegistry registry;
    private static SessionFactory factory;

    @BeforeAll
    static void buildTheModelWithoutADatabase() throws Exception {
        registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", "false")
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .build();
        MetadataSources sources = new MetadataSources(registry);
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Entity.class));
        for (var candidate : scanner.findCandidateComponents("com.buyology.ecommerce")) {
            sources.addAnnotatedClass(Class.forName(candidate.getBeanClassName()));
        }
        factory = sources.buildMetadata().buildSessionFactory();
    }

    @AfterAll
    static void tearDown() {
        if (factory != null) factory.close();
        StandardServiceRegistryBuilder.destroy(registry);
    }

    @Configuration
    @EnableJpaRepositories(basePackages = "com.buyology.ecommerce.distributor",
            entityManagerFactoryRef = "offlineModel", transactionManagerRef = "offlineTransactions")
    static class RepositoryWiring {

        @Bean
        EntityManagerFactory offlineModel() {
            return factory;
        }

        @Bean
        PlatformTransactionManager offlineTransactions() {
            return new JpaTransactionManager(factory);
        }
    }

    @Test
    void everyDistributorRepositoryAndItsQueriesBuild() {
        try (var context = new AnnotationConfigApplicationContext(RepositoryWiring.class)) {
            var repositories = context.getBeansOfType(JpaRepository.class);
            assertThat(repositories.keySet()).hasSizeGreaterThanOrEqualTo(23);
            assertThat(repositories.keySet()).anyMatch(name -> name.contains("distributorOrderUnitRepository"));
        }
    }
}
