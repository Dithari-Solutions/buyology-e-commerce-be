package com.buyology.ecommerce.partnership;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The dashboard's per-site lists against real Postgres: the native insert stores the market, and
 * each list holds only its own site's requests.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
class PartnershipRequestMarketIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired
    private PartnershipRequestRepository repository;

    @Test
    void eachPartnerSiteListsOnlyItsOwnRequests() {
        UUID main = UUID.randomUUID(), india = UUID.randomUUID();
        assertEquals(1, repository.insertOnce(main, "{}", null));
        assertEquals(1, repository.insertOnce(india, "{}", "IN"));
        assertEquals(0, repository.insertOnce(india, "{}", "IN"), "a retried submission is stored once");

        var page = PageRequest.of(0, 25);
        assertEquals(2, repository.findAllByOrderByCreatedAtDesc(page).getTotalElements());
        var indiaOnly = repository.findAllByMarketOrderByCreatedAtDesc("IN", page);
        assertEquals(1, indiaOnly.getTotalElements());
        assertEquals(india, indiaOnly.getContent().get(0).getId());
        assertEquals("IN", indiaOnly.getContent().get(0).getMarket());
        var mainOnly = repository.findAllByMarketIsNullOrderByCreatedAtDesc(page);
        assertEquals(1, mainOnly.getTotalElements());
        assertEquals(main, mainOnly.getContent().get(0).getId());
    }
}
