package com.buyology.ecommerce.privacy.service;

import com.buyology.ecommerce.privacy.repository.CookieConsentRepository;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * The cookie table names Dithari as the provider of its own storage, while the cookie NAMES stay exactly as
 * the browsers already hold them, and the policy version stays, so consents already given remain valid.
 */
class CookieConsentBrandTest {

    private final CookieConsentService service = new CookieConsentService(mock(CookieConsentRepository.class), 365);

    @Test
    void firstPartyStorageIsProvidedByDithari() {
        var cookies = service.policy().cookies();

        assertTrue(cookies.stream().noneMatch(c -> c.provider().contains("Buyology")), cookies.toString());
        assertTrue(cookies.stream().anyMatch(c -> c.provider().equals("Dithari API") && c.name().equals("refresh_token")));
        assertTrue(cookies.stream().anyMatch(c -> c.provider().equals("Google Analytics")), "third parties keep their names");
    }

    @Test
    void cookieNamesAndThePolicyVersionAreUnchanged() {
        var names = service.policy().cookies().stream().map(CookieConsentService.CookieDetail::name).toList();

        assertTrue(names.contains("buyology-consent"));
        assertTrue(names.contains("buyology-lang / buyo-region-choice / buyo-signed-in"));
        assertEquals("2026-10-16", service.policy().version());
        assertEquals("2026-10-16", CookieConsentService.POLICY_VERSION);
    }

    @Test
    void aDecisionFromADithariStoreKeepsItsHost() {
        // The Dithari store's cookie notice tells customers the record keeps the originating website host.
        assertEquals("dithari.com", CookieConsentService.sourceHost("https://dithari.com"));
        assertEquals("in.dithari.com", CookieConsentService.sourceHost("https://in.dithari.com/en/cart"));
        assertEquals("buyology.online", CookieConsentService.sourceHost("https://buyology.online/"));
    }

    @Test
    void lookAlikeHostsAreStillDropped() {
        assertNull(CookieConsentService.sourceHost("https://dithari.com.attacker.example/"));
        assertNull(CookieConsentService.sourceHost("https://notdithari.com"));
        assertNull(CookieConsentService.sourceHost("https://attacker.example/?host=dithari.com"));
    }
}
