package com.buyology.ecommerce.story.service;

import com.buyology.ecommerce.common.enums.Language;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.story.domain.Story;
import com.buyology.ecommerce.story.domain.StoryMedia;
import com.buyology.ecommerce.story.domain.StoryTranslation;
import com.buyology.ecommerce.story.dto.StorySummaryResponse;
import com.buyology.ecommerce.story.repository.StoryRepository;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * What the public story feed holds from the connection pool while readers wait for a slow load, against
 * a real Hikari pool and Postgres.
 *
 * <p>Run both ways SPRING_JPA_OPEN_IN_VIEW can be set. Production runs with it on, where each request
 * thread has an open session. With it off, a load that relied on that session would throw on its first
 * lazy read, which is why the load has its own transaction rather than none.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({StoryService.class, StoryEngagementWriter.class})
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.hikari.maximum-pool-size=3"
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class StoryFeedConnectionIT {

    private static final int READERS = 4;

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired StoryService service;
    @Autowired StoryRepository stories;
    @Autowired DataSource dataSource;
    @Autowired EntityManagerFactory entityManagerFactory;
    @MockitoBean ContaboObjectService contabo;

    @Test
    void withOpenInViewOffReadersQueueingBehindASlowLoadHoldNoConnections() throws Exception {
        assertReadersHoldNothing(Language.EN, read -> read);
    }

    @Test
    void withOpenInViewOnReadersQueueingBehindASlowLoadHoldNoConnections() throws Exception {
        assertReadersHoldNothing(Language.AZ, this::insideAnOpenSession);
    }

    /** What OpenEntityManagerInViewInterceptor does around a request. */
    private Callable<List<StorySummaryResponse>> insideAnOpenSession(Callable<List<StorySummaryResponse>> read) {
        return () -> {
            EntityManager session = entityManagerFactory.createEntityManager();
            TransactionSynchronizationManager.bindResource(entityManagerFactory, new EntityManagerHolder(session));
            try {
                return read.call();
            } finally {
                TransactionSynchronizationManager.unbindResource(entityManagerFactory);
                session.close();
            }
        };
    }

    private void assertReadersHoldNothing(Language language,
            UnaryOperator<Callable<List<StorySummaryResponse>>> request) throws Exception {
        Story story = new Story(UUID.randomUUID());
        StoryTranslation translation = new StoryTranslation();
        translation.setLanguage(language);
        translation.setTitle("Summer sale");
        story.addTranslation(translation);
        story.addMedia(new StoryMedia(story, "IMAGE", "stories/1/a.jpg", null, 0));
        stories.save(story);

        // Presigning runs in the middle of the load, so the load stops here with its transaction open.
        CountDownLatch loading = new CountDownLatch(1), release = new CountDownLatch(1);
        when(contabo.getPresignedUrl(any())).thenAnswer(call -> {
            loading.countDown();
            assertTrue(release.await(30, TimeUnit.SECONDS));
            return "https://cdn.example/" + call.getArgument(0);
        });
        var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();

        Callable<List<StorySummaryResponse>> read =
                request.apply(() -> service.getPublicStories(language, null).getBody().getData());
        ExecutorService executor = Executors.newCachedThreadPool();
        try {
            Future<List<StorySummaryResponse>> loader = executor.submit(read);
            assertTrue(loading.await(30, TimeUnit.SECONDS));
            List<Future<List<StorySummaryResponse>>> readers = new ArrayList<>();
            for (int i = 0; i < READERS; i++) readers.add(executor.submit(read));
            Thread.sleep(1_000); // inside the cache's wait, so every reader is parked on the lock

            assertEquals(1, pool.getActiveConnections(), "only the load may hold a connection");
            assertEquals(0, pool.getThreadsAwaitingConnection(), "no reader may be queueing for one");

            release.countDown();
            readers.add(loader);
            for (Future<List<StorySummaryResponse>> reader : readers) {
                List<StorySummaryResponse> feed = reader.get(30, TimeUnit.SECONDS);
                assertEquals("Summer sale", feed.get(0).title());
                assertEquals(1, feed.get(0).media().size(), "the lazy collections must have loaded");
            }
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }
}
