package com.buyology.ecommerce.infrastructure.catalogue;

import jakarta.servlet.http.HttpServletRequestWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.*;

/** Only this process, over loopback, can mark a request as a background reload. */
class CatalogueRefreshAuthTest {

    private final CatalogueRefreshAuth auth = new CatalogueRefreshAuth();

    private static MockHttpServletRequest from(String address, String token) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/product");
        request.setRemoteAddr(address);
        if (token != null) request.addHeader(CatalogueRefreshAuth.HEADER, token);
        return request;
    }

    @Test
    void theRightSecretOverLoopbackIsAReload() {
        assertTrue(auth.isInternalRefresh(from("127.0.0.1", auth.token())));
        assertTrue(auth.isInternalRefresh(from("0:0:0:0:0:0:0:1", auth.token())));
        assertTrue(auth.isInternalRefresh(from("::1", auth.token())));
    }

    @Test
    void anyOtherSecretIsNot() {
        assertFalse(auth.isInternalRefresh(from("127.0.0.1", null)));
        assertFalse(auth.isInternalRefresh(from("127.0.0.1", "guess")));
        assertFalse(auth.isInternalRefresh(from("127.0.0.1", new CatalogueRefreshAuth().token())),
                "each process draws its own");
    }

    @Test
    void theRightSecretFromAnywhereElseIsNot() {
        assertFalse(auth.isInternalRefresh(from("10.0.0.7", auth.token())));
        assertFalse(auth.isInternalRefresh(from("203.0.113.9", auth.token())));
        assertFalse(auth.isInternalRefresh(from("localhost", auth.token())), "names are never looked up");
    }

    @Test
    void aForwardedHeaderCannotPretendToBeLoopback() {
        MockHttpServletRequest socket = from("203.0.113.9", auth.token());
        // What ForwardedHeaderFilter hands on when a visitor sends X-Forwarded-For: 127.0.0.1.
        HttpServletRequestWrapper rewritten = new HttpServletRequestWrapper(socket) {
            @Override
            public String getRemoteAddr() {
                return "127.0.0.1";
            }
        };
        assertFalse(auth.isInternalRefresh(rewritten));
    }

    @Test
    void theSecretIsLongAndUnguessable() {
        assertTrue(auth.token().length() >= 40);
        assertNotEquals(auth.token(), new CatalogueRefreshAuth().token());
    }
}
