package com.buyology.ecommerce.erpnext.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.buyology.ecommerce.erpnext.config.ErpNextProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A customer lookup puts the buyer's email or name in the URL query, because Frappe's list API filters
 * there. The value has to reach ERPNext intact, and it must not be copied into our logs on the way.
 */
class ErpNextClientPersonalDataTest {

    private static final String EMAIL = "ann+shop@example.com";
    private static final String FILTERS = "[[\"email_id\",\"=\"," + ErpNextClient.quote(EMAIL) + "]]";

    private final AtomicReference<String> rawQuery = new AtomicReference<>();
    private final AtomicReference<String> decodedQuery = new AtomicReference<>();
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(ErpNextClient.class);
    private HttpServer server;
    private ErpNextClient client;

    @BeforeEach
    void startStub() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            rawQuery.set(exchange.getRequestURI().getRawQuery());
            decodedQuery.set(exchange.getRequestURI().getQuery());
            byte[] out = "{\"data\":[{\"name\":\"CUST-1\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        ErpNextProperties properties = new ErpNextProperties();
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.setApiKey("key");
        properties.setApiSecret("secret");
        client = new ErpNextClient(properties, new ObjectMapper());
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void stopStub() {
        logger.detachAppender(logs);
        server.stop(0);
    }

    @Test
    void aPlusInAnEmailSurvivesTheTripToErpNext() {
        assertEquals("CUST-1", client.findDocumentName("Customer", FILTERS));

        // A bare + in a query string is a space to the server, so the lookup would ask for
        // "ann shop@example.com" and miss the customer.
        assertTrue(rawQuery.get().contains("ann%2Bshop%40example.com"), rawQuery.get());
        assertTrue(decodedQuery.get().contains(EMAIL), decodedQuery.get());
    }

    @Test
    void theLookupLogsThePathButNotThePersonalValue() {
        client.findDocumentName("Customer", FILTERS);

        assertFalse(logs.list.isEmpty(), "the request should still be logged");
        logs.list.forEach(event -> {
            assertFalse(event.getFormattedMessage().contains("example.com"), event.getFormattedMessage());
            assertFalse(event.getFormattedMessage().contains("ann"), event.getFormattedMessage());
        });
        assertTrue(logs.list.stream().anyMatch(event -> event.getFormattedMessage().contains("/api/resource/Customer")));
    }

    @Test
    void aFailedLookupKeepsThePersonalValueOutOfTheException() {
        server.stop(0);

        ErpNextClient.ErpNextException failure = assertThrows(ErpNextClient.ErpNextException.class,
                () -> client.findDocumentName("Customer", FILTERS));

        assertTrue(failure.getMessage().contains("/api/resource/Customer"), failure.getMessage());
        assertFalse(failure.getMessage().contains("example.com"), failure.getMessage());
        assertFalse(failure.getMessage().contains("filters"), failure.getMessage());
    }
}
