package com.buyology.ecommerce.auth.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Who may sign in without the authenticator code: a listed service account that also presents the exempt
 * key, never a superadmin, and nobody at all by default.
 */
class MfaExemptionsTest {

    private static final String N8N = "n8n@dithari.com";
    private static final String KEY = "exempt-key-0123456789-abcdefghijklmnopqrstuvwxyz";

    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private final UserRoleRepository roles = mock(UserRoleRepository.class);
    private final Logger logger = (Logger) LoggerFactory.getLogger(MfaExemptions.class);
    private final ListAppender<ILoggingEvent> logged = new ListAppender<>();

    @AfterEach
    void detach() {
        logger.detachAppender(logged);
    }

    private MfaExemptions exemptions(String emails, String key) {
        return new MfaExemptions(true, emails, key, credentials, roles);
    }

    private static AuthCredentials login(String email, String provider) {
        AuthCredentials login = new AuthCredentials();
        login.setId(UUID.randomUUID());
        login.setUserId(UUID.randomUUID());
        login.setEmail(email);
        login.setProvider(provider);
        return login;
    }

    private static MockHttpServletRequest signIn(String key) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/auth/admin/signin");
        if (key != null) {
            request.addHeader(MfaExemptions.HEADER, key);
        }
        return request;
    }

    @Test
    void nobodyIsExemptByDefault() {
        MfaExemptions none = exemptions("", "");

        assertFalse(none.active());
        assertFalse(none.isExempt(login(N8N, "LOCAL"), List.of("ADMIN"), signIn(KEY)));
    }

    @Test
    void aListedServiceAccountWithTheKeyIsExempt() {
        assertTrue(exemptions(N8N, KEY).isExempt(login(N8N, "LOCAL"), List.of("ADMIN"), signIn(KEY)));
    }

    @Test
    void thePasswordAloneIsNotEnough() {
        MfaExemptions exemptions = exemptions(N8N, KEY);
        AuthCredentials n8n = login(N8N, "LOCAL");

        assertFalse(exemptions.isExempt(n8n, List.of("ADMIN"), signIn(null)), "no key sent");
        assertFalse(exemptions.isExempt(n8n, List.of("ADMIN"), signIn(KEY + "x")), "a wrong key");
        assertFalse(exemptions.isExempt(n8n, List.of("ADMIN"), signIn("")), "an empty key");
        assertFalse(exemptions.isExempt(n8n, List.of("ADMIN"), null), "no request at all");
    }

    @Test
    void aListWithoutAKeyExemptsNobody() {
        MfaExemptions noKey = exemptions(N8N, "");

        assertFalse(noKey.active());
        assertFalse(noKey.isExempt(login(N8N, "LOCAL"), List.of("ADMIN"), signIn(KEY)));
    }

    @Test
    void aSuperadminIsNeverExempt() {
        MfaExemptions exemptions = exemptions(N8N, KEY);

        assertFalse(exemptions.isExempt(login(N8N, "LOCAL"), List.of("ADMIN", "SUPERADMIN"), signIn(KEY)));
        assertFalse(exemptions.isExempt(login(N8N, "LOCAL"), List.of("superadmin"), signIn(KEY)));
    }

    @Test
    void onlyAListedPasswordSignInIsExempt() {
        MfaExemptions exemptions = exemptions(N8N, KEY);

        assertFalse(exemptions.isExempt(login("someone.else@dithari.com", "LOCAL"), List.of("ADMIN"), signIn(KEY)));
        assertFalse(exemptions.isExempt(login(N8N, "GOOGLE"), List.of("ADMIN"), signIn(KEY)), "not a password sign-in");
        assertFalse(exemptions.isExempt(login(null, "LOCAL"), List.of("ADMIN"), signIn(KEY)));
    }

    @Test
    void theListIgnoresCaseAndSpaces() {
        MfaExemptions exemptions = exemptions("  N8N@Dithari.com , ops-bot@dithari.com,, ", KEY);

        assertEquals(java.util.Set.of(N8N, "ops-bot@dithari.com"), exemptions.emails());
        assertTrue(exemptions.isExempt(login("N8n@DITHARI.com", "local"), List.of(), signIn(KEY)));
    }

    @Test
    void aShortOrSpacedKeyStopsTheStartUp() {
        assertThrows(IllegalStateException.class, () -> exemptions(N8N, "too-short"));
        assertThrows(IllegalStateException.class, () -> exemptions(N8N, KEY + "\n"));
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> exemptions(N8N, "x".repeat(MfaExemptions.MIN_KEY_LENGTH - 1)));
        assertFalse(refused.getMessage().contains("xxxx"), "the message never repeats the value");
    }

    @Test
    void theStartUpLogSaysWhoIsExemptAndNeverTheKey() {
        AuthCredentials n8n = login(N8N, "LOCAL");
        AuthCredentials boss = login("owner@dithari.com", "LOCAL");
        when(credentials.findAllByEmailIgnoreCase(N8N)).thenReturn(List.of(n8n));
        when(credentials.findAllByEmailIgnoreCase("owner@dithari.com")).thenReturn(List.of(boss));
        when(credentials.findAllByEmailIgnoreCase("ghost@dithari.com")).thenReturn(List.of());
        when(roles.findRoleNamesByUserId(n8n.getUserId())).thenReturn(List.of("ADMIN"));
        when(roles.findRoleNamesByUserId(boss.getUserId())).thenReturn(List.of("SUPERADMIN"));
        logged.start();
        logger.addAppender(logged);

        exemptions(N8N + ",owner@dithari.com,ghost@dithari.com", KEY).logConfiguration();

        String log = String.join("\n", logged.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertTrue(log.contains("Exempt from the authenticator code when the sign-in carries X-MFA-Exempt-Key: "
                + N8N + " (roles: ADMIN)"), log);
        assertTrue(log.contains("Not exempt: owner@dithari.com is a SUPERADMIN"), log);
        assertTrue(log.contains("Not exempt: ghost@dithari.com has no password sign-in"), log);
        assertFalse(log.contains(KEY), "the key is never logged");
    }

    @Test
    void aListWithoutAKeyIsReportedAtStartUp() {
        logged.start();
        logger.addAppender(logged);

        exemptions(N8N, "").logConfiguration();

        assertTrue(logged.list.stream().anyMatch(e -> e.getFormattedMessage().contains("MFA_EXEMPT_KEY is not set")));
    }
}
