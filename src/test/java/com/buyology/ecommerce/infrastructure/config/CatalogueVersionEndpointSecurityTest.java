package com.buyology.ecommerce.infrastructure.config;

import com.buyology.ecommerce.infrastructure.catalogue.CatalogueVersionController;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueVersionService;
import com.buyology.ecommerce.infrastructure.catalogue.CatalogueVersionView;
import com.buyology.ecommerce.role.RbacPolicy;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.DispatcherServletAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The catalogue version through the production security chain: open to anyone, readable cross-origin
 * by the storefront, and the admin refresh closed to everyone else.
 */
class CatalogueVersionEndpointSecurityTest {

    private static final String STOREFRONT = "https://buyology.online";

    // The controller is imported, not built with `new`, so Spring picks its constructor exactly as the
    // application does. Built by hand, this test passed while the real application could not start.
    @Configuration(proxyBeanMethods = false)
    @Import(CatalogueVersionController.class)
    static class Catalogue {
        final CatalogueVersionService versions = mock(CatalogueVersionService.class);

        Catalogue() {
            when(versions.snapshot()).thenReturn(
                    new CatalogueVersionView.Snapshot(12, Instant.parse("2026-12-04T10:15:30Z"), 0, 0));
        }

        @Bean CatalogueVersionService catalogueVersionService() { return versions; }
        @Bean(name = "rbacPolicy") RbacPolicy rbacPolicy() { return mock(RbacPolicy.class); }
    }

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withUserConfiguration(SecurityConfigActuatorAccessTest.Repositories.class, Catalogue.class, SecurityConfig.class)
            .withConfiguration(AutoConfigurations.of(
                    JacksonAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class,
                    DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class,
                    SecurityAutoConfiguration.class))
            .withPropertyValues("app.cors.allowed-origins=https://dashboard.buyology.online");

    private interface Check {
        void against(MockMvc mvc, CatalogueVersionService versions) throws Exception;
    }

    private void withApp(Check check) {
        runner.run(context -> {
            MockMvc mvc = MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
                    .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                    .build();
            check.against(mvc, context.getBean(CatalogueVersionService.class));
        });
    }

    @Test
    void anyoneCanReadTheVersion() {
        withApp((mvc, versions) -> {
            MockHttpServletResponse response = mvc.perform(get("/api/catalogue/version")).andReturn().getResponse();
            assertEquals(200, response.getStatus());
            assertTrue(response.getContentAsString().contains("\"version\":12"));
            assertTrue(response.getContentAsString().contains("\"changedAt\":\"2026-12-04T10:15:30Z\""));
            assertEquals("no-store", response.getHeader("Cache-Control"));
            assertNull(response.getHeader("Set-Cookie"), "a poll opens no session");
        });
    }

    @Test
    void theStorefrontCanReadItFromTheBrowser() {
        withApp((mvc, versions) -> {
            MockHttpServletResponse preflight = mvc.perform(options("/api/catalogue/version")
                    .header("Origin", STOREFRONT)
                    .header("Access-Control-Request-Method", "GET")).andReturn().getResponse();
            assertEquals(200, preflight.getStatus());
            assertEquals(STOREFRONT, preflight.getHeader("Access-Control-Allow-Origin"));

            MockHttpServletResponse read = mvc.perform(get("/api/catalogue/version").header("Origin", STOREFRONT))
                    .andReturn().getResponse();
            assertEquals(200, read.getStatus());
            assertEquals(STOREFRONT, read.getHeader("Access-Control-Allow-Origin"));
        });
    }

    @Test
    void onlyAnAdminCanAnnounceAChange() {
        withApp((mvc, versions) -> {
            assertTrue(mvc.perform(post("/api/admin/catalogue/refresh")).andReturn().getResponse().getStatus() >= 400);
            assertEquals(403, mvc.perform(post("/api/admin/catalogue/refresh")
                    .header("Authorization", "Bearer customer-token")).andReturn().getResponse().getStatus());
            verify(versions, never()).requestBump("manual refresh");

            assertEquals(200, mvc.perform(post("/api/admin/catalogue/refresh")
                    .header("Authorization", "Bearer superadmin-token")).andReturn().getResponse().getStatus());
            verify(versions).requestBump("manual refresh");
        });
    }
}
