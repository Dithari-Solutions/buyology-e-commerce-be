package com.buyology.ecommerce.cart.repository;

import com.buyology.ecommerce.order.repository.OrderItemRepository;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductVariantRepository;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.TransactionRequiredException;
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
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Parses this change's hand-written queries against the real entity model, with no database.
 *
 * <p>A mistyped path or enum in a {@code @Query} is a startup failure in production and nothing at all
 * in a mocked unit test, and only the integration tests would otherwise see it. Hibernate can build the
 * whole model and translate a query without a connection, so these fail here instead, in seconds.
 */
class RepositoryQueryParsingTest {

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

    private static void assertParses(Class<?> repository, String methodName) {
        assertParses(methodName, query(repository, methodName).value());
    }

    private static Query query(Class<?> repository, String methodName) {
        Method method = Arrays.stream(repository.getMethods())
                .filter(candidate -> candidate.getName().equals(methodName))
                .findFirst()
                .orElseThrow();
        return method.getAnnotation(Query.class);
    }

    private static void assertParses(String methodName, String query) {
        assertDoesNotThrow(() -> {
            try (var session = factory.openSession()) {
                session.createQuery(query, Object.class);
            }
        }, methodName);
    }

    @Test
    void theOpenCartLinesQueryParses() {
        assertParses(CartItemRepository.class, "findOpenCartLinesByUserId");
    }

    @Test
    void theCategoryLineageQueryParses() {
        assertParses(ProductRepository.class, "findCategoryLineageByProductIds");
    }

    @Test
    void thePayoutQueryParses() {
        assertParses(OrderItemRepository.class, "findPayoutEligibleBySupplierId");
    }

    @Test
    void theAdminProductListQueryAndItsCountParse() {
        Query sorted = query(ProductRepository.class, "searchAdminSorted");
        assertParses("searchAdminSorted", sorted.value());
        assertParses("searchAdminSorted count", sorted.countQuery());
    }

    @Test
    void theSkuLookupQueriesParse() {
        assertParses(ProductRepository.class, "findAllBySkuIgnoreCase");
        assertParses(ProductVariantRepository.class, "findAllBySkuIgnoreCaseWithProduct");
    }

    @Test
    void theAdminOrderListQueryParses() {
        assertParses(OrderRepository.class, "findAllWithFilters");
    }

    // ── Proof that the above can fail ─────────────────────────────────────────

    private static void assertRefused(String query) {
        assertThrows(RuntimeException.class, () -> {
            try (var session = factory.openSession()) {
                session.createQuery(query, Object.class);
            }
        }, query);
    }

    @Test
    void aMistypedPathIsCaught() {
        assertRefused("SELECT c.noSuchField FROM Cart c");
    }

    @Test
    void aMistypedEnumConstantIsCaught() {
        assertRefused("SELECT c FROM Cart c WHERE c.status = "
                + "com.buyology.ecommerce.cart.domain.Cart.CartStatus.NO_SUCH_STATUS");
    }

    // ── The lock is reachable through the real repository ─────────────────────

    @Configuration
    @EnableJpaRepositories(basePackageClasses = CartRepository.class,
            entityManagerFactoryRef = "offlineModel", transactionManagerRef = "offlineTransactions")
    static class RepositoryWiring {

        // Shared with the parsing tests: closing this context must not close the factory under them.
        @Bean(destroyMethod = "")
        EntityManagerFactory offlineModel() {
            return factory;
        }

        @Bean
        PlatformTransactionManager offlineTransactions() {
            return new JpaTransactionManager(factory);
        }
    }

    @Test
    void cartRepositoryReachesTheLockImplementation() {
        // Spring Data finds CartRowLockImpl by naming convention, and a rename fails only at startup.
        // Refusing for want of a transaction proves the call got as far as the EntityManager: the lock
        // is only a lock inside one, and that is what this says to a caller who forgot.
        try (var context = new AnnotationConfigApplicationContext(RepositoryWiring.class)) {
            CartRepository carts = context.getBean(CartRepository.class);

            assertThrows(TransactionRequiredException.class,
                    () -> carts.lockForEdit(new com.buyology.ecommerce.cart.domain.Cart()));
        }
    }
}
