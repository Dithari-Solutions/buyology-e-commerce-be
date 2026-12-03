package com.buyology.ecommerce.infrastructure.catalogue;

import com.buyology.ecommerce.analytics.domain.SiteVisit;
import com.buyology.ecommerce.analytics.repository.SiteVisitRepository;
import com.buyology.ecommerce.product.domain.Brand;
import com.buyology.ecommerce.product.repository.BrandRepository;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import org.hibernate.cfg.AvailableSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Change detection with real Hibernate SQL against a real Postgres: an entity save, a bulk JPQL
 * update and a native update each bump the catalogue version after commit, a rollback bumps nothing,
 * and a write to any other table is ignored. The statements are the ones Hibernate actually
 * generates, aliases and all, which the unit test can only imitate.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(CatalogueChangeDetectionIT.Detection.class)
class CatalogueChangeDetectionIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    static final CatalogueVersionServiceTest.FakeStore STORE = new CatalogueVersionServiceTest.FakeStore();
    static final List<String> HEARD = new CopyOnWriteArrayList<>();

    @TestConfiguration
    static class Detection {
        @Bean
        CatalogueVersionService catalogueVersionService() {
            return new CatalogueVersionService(STORE, CatalogueCacheSettings.defaults().withBumpTiming(
                    Duration.ofMillis(20), Duration.ofMillis(20), Duration.ofMillis(1)),
                    java.time.Clock.systemUTC(), Executors.newSingleThreadScheduledExecutor());
        }

        @Bean
        HibernatePropertiesCustomizer catalogueChangeDetection(CatalogueVersionService versions) {
            CatalogueChangeDetector detector = new CatalogueChangeDetector((reason, stockOnly) -> {
                HEARD.add(reason);
                versions.bumpAfterCommit(reason, stockOnly);
            });
            return properties -> properties.put(AvailableSettings.STATEMENT_INSPECTOR, detector);
        }
    }

    @Autowired BrandRepository brands;
    @Autowired ProductRepository products;
    @Autowired StoreProductRepository storeProducts;
    @Autowired SiteVisitRepository visits;
    @Autowired PlatformTransactionManager transactions;

    @BeforeEach
    void reset() throws InterruptedException {
        Thread.sleep(100); // let any bump from the previous test land first
        HEARD.clear();
        STORE.bumpTimes.clear();
    }

    private void awaitBumps(int expected) throws InterruptedException {
        long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (STORE.bumpTimes.size() < expected) {
            assertTrue(System.nanoTime() < giveUp, "expected " + expected + " bumps, saw " + STORE.bumpTimes.size());
            Thread.sleep(10);
        }
        Thread.sleep(150);
        assertEquals(expected, STORE.bumpTimes.size());
    }

    @Test
    void anEntitySaveAndUpdateBumpOnceTheirTransactionCommits() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        UUID id = tx.execute(status -> {
            Brand brand = brands.saveAndFlush(new Brand());
            brand.setStatus("INACTIVE");
            brands.flush();
            assertTrue(STORE.bumpTimes.isEmpty(), "nothing before commit");
            return brand.getId();
        });
        assertNotNull(id);
        assertTrue(HEARD.contains("write to brands"), HEARD.toString());
        awaitBumps(1);
    }

    @Test
    void aRolledBackWriteBumpsNothing() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            brands.saveAndFlush(new Brand());
            status.setRollbackOnly();
        });
        assertFalse(HEARD.isEmpty(), "the write was seen");
        Thread.sleep(200);
        assertTrue(STORE.bumpTimes.isEmpty());
    }

    @Test
    void bulkJpqlUpdatesAreHeardAndStockCountsAreRecognisedAsSuch() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> products.decrementStockIfAvailable(UUID.randomUUID(), 1));
        assertEquals(List.of("stock in products"), HEARD, "Hibernate's own SQL for the order stock take");
        awaitBumps(1);

        HEARD.clear();
        tx.executeWithoutResult(status -> products.detachWarrantyPreset(UUID.randomUUID(), Instant.now()));
        assertEquals(List.of("write to products"), HEARD);
        awaitBumps(2);
    }

    @Test
    void nativeUpdatesAreHeard() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> storeProducts.returnStoreStock(UUID.randomUUID(), UUID.randomUUID(), 1));
        assertEquals(List.of("stock in store_products"), HEARD);
        awaitBumps(1);
    }

    @Test
    void readsAndOtherTablesAreIgnored() throws Exception {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            brands.findAll();
            products.findAll();
            SiteVisit visit = new SiteVisit();
            visit.setVisitorId("visitorAAA");
            visit.setSessionId("sessionS111");
            visit.setPath("/en");
            visit.setVisitDay(LocalDate.now());
            visit.setCreatedAt(Instant.now());
            visits.saveAndFlush(visit);
        });
        Thread.sleep(200);
        assertTrue(HEARD.isEmpty(), HEARD.toString());
        assertTrue(STORE.bumpTimes.isEmpty());
    }
}
