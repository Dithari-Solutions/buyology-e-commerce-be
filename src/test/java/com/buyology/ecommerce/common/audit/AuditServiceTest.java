package com.buyology.ecommerce.common.audit;

import com.buyology.ecommerce.infrastructure.config.AsyncConfig;
import com.buyology.ecommerce.infrastructure.web.ClientIpResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Who did it and from where must be read on the request's own thread.
 *
 * <p>{@code log} used to be {@code @Async} itself, and read the security context and the request on the
 * pool thread, where neither exists: the actor, IP and user-agent columns were empty on nearly every row,
 * as the comment in CustomerEmailController noted. Now only the save is async.
 */
class AuditServiceTest {

    private final AuditEventWriter writer = mock(AuditEventWriter.class);

    @AfterEach
    void cleanUp() {
        SecurityContextHolder.clearContext();
        RequestContextHolder.resetRequestAttributes();
    }

    private static MockHttpServletRequest requestFrom(String peer, String forwardedFor, String userAgent) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/admin/users");
        request.setRemoteAddr(peer);
        if (forwardedFor != null) request.addHeader("X-Forwarded-For", forwardedFor);
        if (userAgent != null) request.addHeader("User-Agent", userAgent);
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        return request;
    }

    private static UUID signedIn() {
        UUID actor = UUID.randomUUID();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(actor, null, List.of()));
        return actor;
    }

    private AuditEvent written() {
        ArgumentCaptor<AuditEvent> event = ArgumentCaptor.forClass(AuditEvent.class);
        verify(writer).write(event.capture());
        return event.getValue();
    }

    @Test
    void theActorIpAndUserAgentAreTakenBeforeTheWriteLeavesTheThread() {
        UUID actor = signedIn();
        requestFrom("10.10.0.3", null, "Mozilla/5.0 (test)");

        new AuditService(writer, ClientIpResolver.untrusting())
                .logSuccess("ADMIN_ROLE_ASSIGN", "Users", "target", "{\"role\":\"STORE_ADMIN\"}");

        AuditEvent event = written();
        assertEquals(actor, event.getActorId());
        assertEquals("10.10.0.3", event.getIpAddress());
        assertEquals("Mozilla/5.0 (test)", event.getUserAgent());
        assertEquals("ADMIN_ROLE_ASSIGN", event.getAction());
        assertEquals("SUCCESS", event.getOutcome());
        assertEquals("{\"role\":\"STORE_ADMIN\"}", event.getMetadata());
    }

    @Test
    void aForgedForwardedForIsNotTakenAsTheAddress() {
        requestFrom("10.10.0.3", "6.6.6.6, 203.0.113.9", null);

        new AuditService(writer, ClientIpResolver.untrusting()).logSuccess("AUTH_LOGIN", "AuthCredentials", "id");
        // Untrusting (the default): the peer. The first X-Forwarded-For value is whatever the client typed.
        assertEquals("10.10.0.3", written().getIpAddress());

        reset(writer);
        new AuditService(writer, new ClientIpResolver(true, "10.10.0.3", ""))
                .logSuccess("AUTH_LOGIN", "AuthCredentials", "id");
        // Trusting our proxy: the hop it appended, never the client's own claim at the left.
        assertEquals("203.0.113.9", written().getIpAddress());
    }

    @Test
    void aLongUserAgentIsCutToTheColumn() {
        requestFrom("10.10.0.3", null, "x".repeat(800));
        new AuditService(writer, ClientIpResolver.untrusting()).logSuccess("MFA_VERIFY", "Users", "id");
        assertEquals(500, written().getUserAgent().length());
    }

    @Test
    void withNoRequestOrSignInTheEventIsStillRecorded() {
        new AuditService(writer, ClientIpResolver.untrusting()).logFailure("AUTH_LOGIN", "AuthCredentials", "x", "invalid_credentials");
        AuditEvent event = written();
        assertNull(event.getActorId());
        assertNull(event.getIpAddress());
        assertEquals("FAILURE", event.getOutcome());
        assertEquals("invalid_credentials", event.getMetadata());
    }

    @Test
    void aFailingWriteNeverFailsTheActionItRecords() {
        doThrow(new IllegalStateException("queue full")).when(writer).write(any());
        assertDoesNotThrow(() -> new AuditService(writer, ClientIpResolver.untrusting())
                .logSuccess("ADMIN_DELETE", "Users", "id"));
    }

    // ── Through the real async proxy ─────────────────────────────────────────

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    static class AsyncAudit {
        final AuditEventRepository repo = mock(AuditEventRepository.class);

        @Bean AuditEventRepository auditEventRepository() { return repo; }
        @Bean ClientIpResolver clientIpResolver() { return ClientIpResolver.untrusting(); }
        @Bean AuditEventWriter auditEventWriter(AuditEventRepository repo) { return new AuditEventWriter(repo); }
        @Bean AuditService auditService(AuditEventWriter writer, ClientIpResolver ips) { return new AuditService(writer, ips); }
    }

    @Test
    void theActorSurvivesTheHopToThePoolThread() {
        new ApplicationContextRunner()
                .withUserConfiguration(AsyncConfig.class, AsyncAudit.class)
                .run(context -> {
                    AuditEventRepository repo = context.getBean(AuditEventRepository.class);
                    CompletableFuture<String> savedOn = new CompletableFuture<>();
                    when(repo.save(any())).thenAnswer(inv -> {
                        savedOn.complete(Thread.currentThread().getName());
                        return inv.getArgument(0);
                    });
                    UUID actor = signedIn();
                    requestFrom("10.10.0.7", null, "Mozilla/5.0 (async)");

                    context.getBean(AuditService.class)
                            .logSuccess("ADMIN_CREATE", "Users", "target", "{\"role\":\"SUPERADMIN\"}");

                    ArgumentCaptor<AuditEvent> saved = ArgumentCaptor.forClass(AuditEvent.class);
                    verify(repo, timeout(5000)).save(saved.capture());
                    String thread = savedOn.get(5, TimeUnit.SECONDS);
                    assertTrue(thread.startsWith("async-"), "saved on " + thread);
                    assertEquals(actor, saved.getValue().getActorId());
                    assertEquals("10.10.0.7", saved.getValue().getIpAddress());
                    assertEquals("Mozilla/5.0 (async)", saved.getValue().getUserAgent());
                });
    }
}
