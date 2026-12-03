package com.buyology.ecommerce.infrastructure.catalogue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** The contract the website polls: its exact JSON, its headers, and how often it can change. */
class CatalogueVersionControllerTest {

    private static final Instant CHANGED = Instant.parse("2026-12-04T10:15:30.250Z");

    private final CatalogueVersionService versions = mock(CatalogueVersionService.class);
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-04T10:20:00Z"));
    /** As ObjectMapperConfig builds it: ISO-8601 dates, not timestamps. */
    private final ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final MockMvc mvc = MockMvcBuilders
            .standaloneSetup(new CatalogueVersionController(versions, clock))
            .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
            .build();

    private MockHttpServletResponse poll() throws Exception {
        return mvc.perform(get("/api/catalogue/version")).andReturn().getResponse();
    }

    @Test
    void theResponseIsTheVersionAndWhenItChangedInTheUsualEnvelope() throws Exception {
        when(versions.snapshot()).thenReturn(new CatalogueVersionView.Snapshot(1_733_300_000_042L, CHANGED, 3, 9));

        MockHttpServletResponse response = poll();

        assertEquals(200, response.getStatus());
        assertEquals("{\"statusCode\":200,\"message\":\"Catalogue version\","
                        + "\"data\":{\"version\":1733300000042,\"changedAt\":\"2026-12-04T10:15:30.250Z\"}}",
                response.getContentAsString(),
                "the local epoch is left out, so replicas never disagree on the number");
        assertEquals("no-store", response.getHeader("Cache-Control"), "no browser or proxy may keep a poll");
        assertTrue(response.getContentType().startsWith("application/json"));
    }

    @Test
    void aPollIsAnsweredFromMemoryForUpToASecond() throws Exception {
        when(versions.snapshot()).thenReturn(new CatalogueVersionView.Snapshot(7, CHANGED, 0, 0));
        assertTrue(poll().getContentAsString().contains("\"version\":7"));

        when(versions.snapshot()).thenReturn(new CatalogueVersionView.Snapshot(8, CHANGED, 0, 0));
        assertTrue(poll().getContentAsString().contains("\"version\":7"));

        clock.advance(Duration.ofSeconds(1));
        assertTrue(poll().getContentAsString().contains("\"version\":8"));
    }

    @Test
    void anAdminCanAnnounceAChangeNoWritePathSaw() throws Exception {
        assertEquals(200, mvc.perform(post("/api/admin/catalogue/refresh")).andReturn().getResponse().getStatus());
        verify(versions).requestBump("manual refresh");
    }
}
