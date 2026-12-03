package com.buyology.ecommerce.infrastructure.catalogue;

import com.buyology.ecommerce.product.domain.Brand;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductSpecOptionRepository;
import com.buyology.ecommerce.store.repository.StoreProductVariantRepository;
import jakarta.persistence.Entity;
import org.hibernate.SessionFactory;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.AvailableSettings;
import org.hibernate.engine.jdbc.connections.spi.ConnectionProvider;
import org.hibernate.query.MutationQuery;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEFAULTS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The detector against the SQL Hibernate really generates for this model: the entity inserts and the
 * repositories' own bulk JPQL, rendered by the production dialect. The JDBC driver is a stub that
 * accepts every statement, so this runs without a database; CatalogueChangeDetectionIT runs the same
 * against Postgres.
 */
class CatalogueChangeDetectorHibernateSqlTest {

    private static final List<String> SQL = new CopyOnWriteArrayList<>();
    private static final List<String> HEARD = new CopyOnWriteArrayList<>();
    private static final CatalogueChangeDetector DETECTOR = new CatalogueChangeDetector(
            (reason, stockOnly) -> HEARD.add(reason + (stockOnly ? " (stock only)" : "")));

    private static StandardServiceRegistry registry;
    private static SessionFactory factory;

    /** Accepts every statement and reports one row written, which is all Hibernate asks of it here. */
    static final class StubConnections implements ConnectionProvider {
        @Override
        public Connection getConnection() throws java.sql.SQLException {
            PreparedStatement statement = mock(PreparedStatement.class);
            when(statement.executeUpdate()).thenReturn(1);
            when(statement.executeBatch()).thenReturn(new int[]{1});
            Connection connection = mock(Connection.class, invocation ->
                    invocation.getMethod().getName().startsWith("prepare") ? statement : RETURNS_DEFAULTS.answer(invocation));
            when(connection.getAutoCommit()).thenReturn(true);
            return connection;
        }
        @Override public void closeConnection(Connection connection) { }
        @Override public boolean supportsAggressiveRelease() { return false; }
        @Override public boolean isUnwrappableAs(Class<?> type) { return false; }
        @Override public <T> T unwrap(Class<T> type) { throw new UnsupportedOperationException(); }
    }

    @BeforeAll
    static void buildTheModel() throws Exception {
        StatementInspector recording = sql -> {
            SQL.add(sql);
            return DETECTOR.inspect(sql);
        };
        registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", "false")
                .applySetting("hibernate.hbm2ddl.auto", "none")
                .applySetting(AvailableSettings.CONNECTION_PROVIDER, new StubConnections())
                .applySetting(AvailableSettings.STATEMENT_INSPECTOR, recording)
                .build();
        MetadataSources sources = new MetadataSources(registry);
        entities().forEach(sources::addAnnotatedClass);
        factory = sources.buildMetadata().buildSessionFactory();
    }

    /** Every @Entity on the main classpath, read from the class files (skipping macOS ._ sidecars). */
    private static List<Class<?>> entities() throws Exception {
        Path root = Path.of(Product.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        List<Class<?>> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".class") || name.startsWith("._") || name.contains("$")) continue;
                String className = root.relativize(file).toString().replace('/', '.').replace(".class", "");
                Class<?> type = Class.forName(className, false, CatalogueChangeDetectorHibernateSqlTest.class.getClassLoader());
                if (type.isAnnotationPresent(Entity.class)) found.add(type);
            }
        }
        return found;
    }

    @AfterAll
    static void close() {
        if (factory != null) factory.close();
        StandardServiceRegistryBuilder.destroy(registry);
    }

    @BeforeEach
    void clear() {
        SQL.clear();
        HEARD.clear();
    }

    private static String jpql(Class<?> repository, String methodName) {
        Method method = Arrays.stream(repository.getMethods())
                .filter(m -> m.getName().equals(methodName) && m.isAnnotationPresent(Query.class))
                .findFirst().orElseThrow();
        return method.getAnnotation(Query.class).value();
    }

    private static void execute(String jpql, Consumer<MutationQuery> bind) {
        try (var session = factory.openSession()) {
            var tx = session.beginTransaction();
            MutationQuery query = session.createMutationQuery(jpql);
            bind.accept(query);
            query.executeUpdate();
            tx.commit();
        }
    }

    @Test
    void theOrderStockTakeIsHeardAsAStockOnlyChange() {
        execute(jpql(ProductRepository.class, "decrementStockIfAvailable"), q -> q
                .setParameter("productId", UUID.randomUUID()).setParameter("qty", 1)
                .setParameter("preOrder", Product.AvailabilityStatus.PRE_ORDER));
        assertEquals(List.of("stock in products (stock only)"), HEARD, SQL.toString());

        clear();
        execute(jpql(ProductRepository.class, "markOutOfStockIfAvailableDepleted"), q -> q
                .setParameter("productId", UUID.randomUUID())
                .setParameter("outOfStock", Product.AvailabilityStatus.OUT_OF_STOCK)
                .setParameter("inStock", Product.AvailabilityStatus.IN_STOCK));
        assertEquals(List.of("stock in products (stock only)"), HEARD, SQL.toString());
    }

    @Test
    void aVariantStockReturnIsHeardThroughItsJoinedPath() {
        execute(jpql(StoreProductVariantRepository.class, "incrementStock"), q -> q
                .setParameter("variantId", UUID.randomUUID()).setParameter("productId", UUID.randomUUID())
                .setParameter("storeId", UUID.randomUUID()).setParameter("qty", 1));
        assertEquals(List.of("stock in store_product_variants (stock only)"), HEARD, SQL.toString());
    }

    @Test
    void aWarrantyUpdateIsAnOrdinaryChange() {
        execute(jpql(ProductRepository.class, "updateWarrantyMonthsForPreset"), q -> q
                .setParameter("presetId", UUID.randomUUID()).setParameter("months", 24).setParameter("now", Instant.now()));
        assertEquals(List.of("write to products"), HEARD, SQL.toString());
    }

    @Test
    void detachingAGlobalSpecIsHeard() {
        execute(jpql(ProductSpecOptionRepository.class, "detachByGlobalGroup"), q -> q
                .setParameter("groupId", UUID.randomUUID()));
        assertEquals(List.of("write to product_spec_options"), HEARD, SQL.toString());
    }

    @Test
    void anEntityInsertIsHeard() {
        try (var session = factory.openSession()) {
            var tx = session.beginTransaction();
            session.persist(new Brand());
            tx.commit();
        }
        assertEquals(List.of("write to brands"), HEARD, SQL.toString());
    }
}
