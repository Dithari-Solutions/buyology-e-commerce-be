package com.buyology.ecommerce.infrastructure.filter;

import com.buyology.ecommerce.infrastructure.catalogue.CatalogueRefreshAuth;
import com.buyology.ecommerce.infrastructure.filter.RateLimitingFilter.RateLimitTier;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The catalogue version poll and this replica's own background reloads never spend a visitor's
 * budget. Behind the proxy every visitor shares one PUBLIC bucket, so both would otherwise eat it.
 */
class RateLimitingFilterCatalogueTest {

    private final List<RateLimitTier> throttled = Collections.synchronizedList(new ArrayList<>());
    private final CatalogueRefreshAuth auth = new CatalogueRefreshAuth();
    private final RateLimitingFilter filter = new RateLimitingFilter(null, new ObjectMapper(), false, "", 0, 0, 0) {
        @Override
        RateLimitTier determineTier(String path) {
            RateLimitTier tier = super.determineTier(path);
            throttled.add(tier);
            return tier;
        }
    };

    private MockHttpServletResponse send(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        assertNotNull(chain.getRequest(), "the request must reach the application");
        return response;
    }

    private static MockHttpServletRequest get(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setRequestURI(path);
        return request;
    }

    @Test
    void theVersionPollIsNeverThrottled() throws Exception {
        send(get("/api/catalogue/version"));
        assertTrue(throttled.isEmpty());
    }

    @Test
    void aBackgroundReloadFromThisProcessIsNotThrottled() throws Exception {
        filter.setCatalogueRefreshAuth(auth);
        MockHttpServletRequest reload = get("/api/product");
        reload.setRemoteAddr("127.0.0.1");
        reload.addHeader(CatalogueRefreshAuth.HEADER, auth.token());
        send(reload);
        assertTrue(throttled.isEmpty());
    }

    @Test
    void aVisitorClaimingToBeAReloadIsThrottledAsUsual() throws Exception {
        filter.setCatalogueRefreshAuth(auth);
        MockHttpServletRequest forged = get("/api/product");
        forged.setRemoteAddr("203.0.113.9");
        forged.addHeader(CatalogueRefreshAuth.HEADER, auth.token());
        send(forged);
        MockHttpServletRequest guessed = get("/api/product");
        guessed.setRemoteAddr("127.0.0.1");
        guessed.addHeader(CatalogueRefreshAuth.HEADER, "guess");
        send(guessed);
        assertEquals(2, throttled.size());
    }

    @Test
    void withoutTheCatalogueCacheNothingChanges() throws Exception {
        MockHttpServletRequest request = get("/api/product");
        request.setRemoteAddr("127.0.0.1");
        request.addHeader(CatalogueRefreshAuth.HEADER, auth.token());
        send(request);
        assertEquals(1, throttled.size());
    }
}
