package com.buyology.ecommerce.notification.repository;

import com.buyology.ecommerce.notification.domain.UserPushToken;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.jpa.repository.Query;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The push-token deletes, translated against the entity with no database (as RepositoryQueryParsingTest
 * does for the cart): a mistyped path in a {@code @Query} is otherwise a startup failure in production.
 */
class PushTokenQueryParsingTest {

    private static StandardServiceRegistry registry;
    private static SessionFactory factory;

    @BeforeAll
    static void buildTheModelWithoutADatabase() {
        registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", "false")
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .build();
        factory = new MetadataSources(registry).addAnnotatedClass(UserPushToken.class)
                .buildMetadata().buildSessionFactory();
    }

    @AfterAll
    static void tearDown() {
        if (factory != null) factory.close();
        StandardServiceRegistryBuilder.destroy(registry);
    }

    private static String queryOf(String methodName) {
        return Arrays.stream(UserPushTokenRepository.class.getMethods())
                .filter(method -> method.getName().equals(methodName))
                .findFirst().orElseThrow()
                .getAnnotation(Query.class).value();
    }

    @ParameterizedTest
    @ValueSource(strings = {"deleteHeldByOthers", "deleteByUserIdAndSessionId", "deleteUnboundByUserId"})
    void theDeleteParses(String methodName) {
        String query = queryOf(methodName);
        assertDoesNotThrow(() -> {
            try (var session = factory.openSession()) {
                session.createMutationQuery(query);
            }
        }, methodName);
    }

    @Test
    void aMistypedPathWouldBeCaught() {
        assertThrows(RuntimeException.class, () -> {
            try (var session = factory.openSession()) {
                session.createMutationQuery("DELETE FROM UserPushToken t WHERE t.noSuchField = 1");
            }
        });
    }
}
