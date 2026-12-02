package com.buyology.ecommerce.monitor;

import com.buyology.ecommerce.auth.domain.AuthCredentials;
import com.buyology.ecommerce.auth.repository.AuthCredentialRepository;
import com.buyology.ecommerce.common.audit.AuditEvent;
import com.buyology.ecommerce.common.audit.AuditEventRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * What the audit feed hands Sentinel, row by row: the cursor, who counts as staff, which ids are
 * hashed, and what is withheld. A customer's email or phone must not leave in any field.
 */
class MonitorAuditFeedTest {

    private static final String TOKEN = "sentinel-feed-test-token-0123456789abcdef";

    private final AuditEventRepository events = mock(AuditEventRepository.class);
    private final UserRoleRepository userRoles = mock(UserRoleRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuthCredentialRepository credentials = mock(AuthCredentialRepository.class);
    private final MonitorToken token = new MonitorToken(TOKEN);
    private final MonitorAuditFeed feed =
            new MonitorAuditFeed(events, userRoles, users, credentials, token, new ObjectMapper());

    private final List<Object[]> roleRows = new ArrayList<>();
    private final List<Users> userRows = new ArrayList<>();
    private final List<AuthCredentials> loginRows = new ArrayList<>();

    MonitorAuditFeedTest() {
        when(userRoles.findUserIdAndRoleNameByUserIdIn(anyCollection())).thenReturn(roleRows);
        when(users.findAllById(any())).thenReturn(userRows);
        when(credentials.findByUserIdIn(anyCollection())).thenReturn(loginRows);
    }

    private static AuditEvent event(Instant at, String action, String outcome, UUID actor,
                                    String entityType, String entityId, String metadata) {
        AuditEvent event = new AuditEvent();
        ReflectionTestUtils.setField(event, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(event, "createdAt", at);
        event.setAction(action);
        event.setOutcome(outcome);
        event.setActorId(actor);
        event.setEntityType(entityType);
        event.setEntityId(entityId);
        event.setMetadata(metadata);
        event.setIpAddress("203.0.113.9");
        event.setUserAgent("Mozilla/5.0");
        return event;
    }

    private UUID person(Users.UserType type, String email, String... roles) {
        UUID id = UUID.randomUUID();
        Users user = new Users();
        user.setId(id);
        user.setUserType(type);
        userRows.add(user);
        for (String role : roles) {
            roleRows.add(new Object[] {id, role});
        }
        AuthCredentials login = new AuthCredentials();
        login.setUserId(id);
        login.setEmail(email);
        login.setProvider("LOCAL");
        loginRows.add(login);
        return id;
    }

    private MonitorAuditFeed.Event only(AuditEvent row) {
        when(events.findMonitorPageFromStart(anyInt())).thenReturn(List.of(row));
        return feed.page(null, null, 500).events().get(0);
    }

    // ── Cursor ───────────────────────────────────────────────────────────────

    @Test
    void aFullPageNamesTheLastRowAsTheNextCursorAtFullPrecision() {
        Instant first = Instant.parse("2026-11-22T10:00:00.123456Z");
        Instant second = Instant.parse("2026-11-22T10:00:00.123457Z");
        AuditEvent a = event(first, "AUTH_LOGIN", "SUCCESS", null, "AuthCredentials", UUID.randomUUID().toString(), null);
        AuditEvent b = event(second, "AUTH_LOGIN", "SUCCESS", null, "AuthCredentials", UUID.randomUUID().toString(), null);
        when(events.findMonitorPageFromStart(2)).thenReturn(List.of(a, b));

        MonitorAuditFeed.Page page = feed.page(null, null, 2);

        assertEquals(2, page.events().size());
        assertEquals("2026-11-22T10:00:00.123456Z", page.events().get(0).at());
        // Microseconds kept: a cursor cut to milliseconds could fall behind its own row and repeat the page.
        assertEquals("2026-11-22T10:00:00.123457Z", page.next().after());
        assertEquals(b.getId().toString(), page.next().afterId());
    }

    @Test
    void aShortPageHasNoNextCursor() {
        AuditEvent a = event(Instant.now(), "MFA_VERIFY", "SUCCESS", null, "Users", UUID.randomUUID().toString(), null);
        when(events.findMonitorPageFromStart(500)).thenReturn(List.of(a));
        assertNull(feed.page(null, null, 500).next());
        when(events.findMonitorPageFromStart(500)).thenReturn(List.of());
        MonitorAuditFeed.Page empty = feed.page(null, null, 500);
        assertTrue(empty.events().isEmpty());
        assertNull(empty.next());
    }

    @Test
    void theCursorReachesTheQueryAndAnInstantAloneMeansStrictlyAfterIt() {
        Instant after = Instant.parse("2026-11-22T10:00:00Z");
        UUID afterId = UUID.randomUUID();
        when(events.findMonitorPageAfter(any(), any(), anyInt())).thenReturn(List.of());

        feed.page(after, afterId, 10);
        verify(events).findMonitorPageAfter(after, afterId, 10);

        feed.page(after, null, 10);
        verify(events).findMonitorPageAfter(after, MonitorAuditFeed.AFTER_EVERY_ID, 10);
        verify(events, never()).findMonitorPageFromStart(anyInt());
    }

    @Test
    void theLimitIsBounded() {
        assertThrows(IllegalArgumentException.class, () -> feed.page(null, null, 0));
        assertThrows(IllegalArgumentException.class, () -> feed.page(null, null, 1001));
        when(events.findMonitorPageFromStart(anyInt())).thenReturn(List.of());
        assertDoesNotThrow(() -> feed.page(null, null, 1));
        assertDoesNotThrow(() -> feed.page(null, null, 1000));
    }

    // ── Staff and customers ──────────────────────────────────────────────────

    @Test
    void onlyStaffActorsComeWithAnEmailAndTheLookupIsOncePerPage() {
        UUID staff = person(Users.UserType.ADMIN, "ops@buyology.online", "STORE_ADMIN");
        UUID legacyAdmin = person(Users.UserType.ADMIN, "legacy@buyology.online");
        UUID support = person(Users.UserType.CUSTOMER, "help@buyology.online", "CUSTOMER_SUPPORT");
        UUID customer = person(Users.UserType.CUSTOMER, "shopper@example.com");
        UUID supplier = person(Users.UserType.ADMIN, "sales@supplier.example", "SUPPLIER");
        List<AuditEvent> rows = new ArrayList<>();
        for (UUID actor : List.of(staff, legacyAdmin, support, customer, supplier, staff, customer)) {
            rows.add(event(Instant.now(), "MFA_RECOVERY_REGEN", "SUCCESS", actor, "Users", actor.toString(), null));
        }
        rows.add(event(Instant.now(), "AUTH_LOGIN", "FAILURE", null, "AuthCredentials", "x@example.com", "invalid_credentials"));
        when(events.findMonitorPageFromStart(anyInt())).thenReturn(rows);

        List<MonitorAuditFeed.Event> page = feed.page(null, null, 500).events();

        assertEquals("ops@buyology.online", page.get(0).actorEmail());
        assertTrue(page.get(0).actorStaff());
        assertEquals("legacy@buyology.online", page.get(1).actorEmail(), "an ADMIN account with no role row");
        assertEquals("help@buyology.online", page.get(2).actorEmail(), "a system staff role on a customer account");
        assertNull(page.get(3).actorEmail(), "customer");
        assertFalse(page.get(3).actorStaff());
        assertEquals(customer.toString(), page.get(3).actorId(), "the id is fine, the address is not");
        assertNull(page.get(4).actorEmail(), "a supplier is an outside company");
        assertFalse(page.get(4).actorStaff());
        assertEquals("ops@buyology.online", page.get(5).actorEmail());
        assertNull(page.get(7).actorId());
        assertFalse(page.get(7).actorStaff());

        // One lookup per table for the whole page, never one per row.
        verify(userRoles, times(1)).findUserIdAndRoleNameByUserIdIn(anyCollection());
        verify(users, times(1)).findAllById(any());
        verify(credentials, times(1)).findByUserIdIn(anyCollection());
        // And only staff addresses are ever fetched.
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<Collection<UUID>> fetched = org.mockito.ArgumentCaptor.forClass(Collection.class);
        verify(credentials).findByUserIdIn(fetched.capture());
        assertEquals(Set.of(staff, legacyAdmin, support), Set.copyOf(fetched.getValue()));
    }

    @Test
    void aPageWithNoActorsLooksNothingUp() {
        when(events.findMonitorPageFromStart(anyInt())).thenReturn(List.of(
                event(Instant.now(), "AUTH_LOGIN", "FAILURE", null, "AuthCredentials", "x@example.com", "invalid_credentials")));
        feed.page(null, null, 500);
        verifyNoInteractions(userRoles, users, credentials);
    }

    @Test
    void theSignInAddressOfStaffIsPreferredToASocialOne() {
        UUID staff = person(Users.UserType.ADMIN, "ops@buyology.online", "STORE_ADMIN");
        AuthCredentials google = new AuthCredentials();
        google.setUserId(staff);
        google.setEmail("ops.personal@gmail.example");
        google.setProvider("GOOGLE");
        loginRows.add(0, google);
        assertEquals("ops@buyology.online",
                only(event(Instant.now(), "ADMIN_ROLE_ASSIGN", "SUCCESS", staff, "Users", UUID.randomUUID().toString(), null))
                        .actorEmail());
    }

    // ── Hashing ──────────────────────────────────────────────────────────────

    @Test
    void theEmailTriedAtAFailedSignInIsHashedNeverSent() {
        MonitorAuditFeed.Event e = only(event(Instant.now(), "AUTH_LOGIN", "FAILURE", null,
                "AuthCredentials", "Someone@Example.com", "invalid_credentials"));
        assertEquals(token.ref("someone@example.com"), e.entityRef());
        assertTrue(e.entityRef().matches("^h:[0-9a-f]{16}$"));
        assertEquals("invalid_credentials", e.reason());
    }

    @Test
    void anIdIsSentAsItIs() {
        String credentialId = UUID.randomUUID().toString();
        assertEquals(credentialId, only(event(Instant.now(), "AUTH_LOGIN", "SUCCESS", null,
                "AuthCredentials", credentialId, null)).entityRef());
        String userId = UUID.randomUUID().toString();
        assertEquals(userId, only(event(Instant.now(), "ADMIN_DELETE", "SUCCESS", null, "Users", userId, null)).entityRef());
    }

    @Test
    void aFailedSignInIsHashedEvenWhenWhatWasTypedLooksLikeAnId() {
        String typed = UUID.randomUUID().toString();
        assertEquals(token.ref(typed), only(event(Instant.now(), "AUTH_LOGIN", "FAILURE", null,
                "AuthCredentials", typed, "email_not_registered")).entityRef());
    }

    @Test
    void anythingElseThatIsNotAnIdIsHashedToo() {
        // A future call site storing a phone number must not leak it through entityRef.
        assertEquals(token.ref("+971501234567"),
                only(event(Instant.now(), "SOMETHING_NEW", "SUCCESS", null, "Users", "+971501234567", null)).entityRef());
    }

    // ── Reason and details ───────────────────────────────────────────────────

    @Test
    void reasonIsSentOnlyWhenItIsAShortCode() {
        assertNull(only(event(Instant.now(), "MFA_RESET", "SUCCESS", null, "Users", UUID.randomUUID().toString(),
                "reset_by=" + UUID.randomUUID())).reason());
        assertNull(only(event(Instant.now(), "AUTH_LOGIN", "FAILURE", null, "AuthCredentials", "a@b.c",
                "someone@example.com")).reason());
        assertNull(only(event(Instant.now(), "AUTH_LOGIN", "FAILURE", null, "AuthCredentials", "a@b.c",
                "x".repeat(41))).reason());
        assertEquals("email_not_registered", only(event(Instant.now(), "AUTH_LOGIN", "FAILURE", null,
                "AuthCredentials", "a@b.c", "email_not_registered")).reason());
    }

    @Test
    void detailsCarryTheAllowListedNamesAndNothingElse() {
        MonitorAuditFeed.Event e = only(event(Instant.now(), "ADMIN_ROLE_ASSIGN", "SUCCESS", null, "Users",
                UUID.randomUUID().toString(),
                "{\"role\":\"SUPERADMIN\",\"from\":\"STORE_ADMIN\",\"to\":\"STORE_ADMIN,SUPERADMIN\","
                        + "\"email\":\"ops@buyology.online\",\"phone\":\"+971501234567\",\"count\":3}"));
        assertEquals(Map.of("role", "SUPERADMIN", "from", "STORE_ADMIN", "to", "STORE_ADMIN,SUPERADMIN", "count", 3L),
                e.details());
        assertNull(e.reason(), "JSON metadata is not a reason");
    }

    @Test
    void anAddressOrPhoneInsideAnAllowedKeyIsDropped() {
        MonitorAuditFeed.Event e = only(event(Instant.now(), "ADMIN_PERMISSION_CHANGE", "SUCCESS", null, "Users",
                UUID.randomUUID().toString(),
                "{\"role\":\"someone@example.com\",\"to\":\"971501234567\",\"permission\":\"order:refund\","
                        + "\"from\":{\"nested\":\"object\"}}"));
        assertEquals(Map.of("permission", "order:refund"), e.details());
    }

    @Test
    void metadataThatIsNotJsonGivesNoDetails() {
        assertEquals(Map.of(), only(event(Instant.now(), "MFA_RESET", "SUCCESS", null, "Users",
                UUID.randomUUID().toString(), "reset_by=x")).details());
        assertEquals(Map.of(), only(event(Instant.now(), "MFA_RESET", "SUCCESS", null, "Users",
                UUID.randomUUID().toString(), "{not json")).details());
        assertEquals(Map.of(), only(event(Instant.now(), "MFA_RESET", "SUCCESS", null, "Users",
                UUID.randomUUID().toString(), null)).details());
    }

    @Test
    void anAddressTypedIntoTheUserAgentIsMasked() {
        AuditEvent row = event(Instant.now(), "AUTH_LOGIN", "FAILURE", null, "AuthCredentials", "a@b.c", "invalid_credentials");
        row.setUserAgent("curl/8.0 contact someone@example.com");
        assertEquals("curl/8.0 contact [email]", only(row).userAgent());
    }

    @Test
    void theOtherFieldsPassThrough() {
        UUID id = UUID.randomUUID();
        AuditEvent row = event(Instant.parse("2026-11-22T10:00:00.123Z"), "MFA_VERIFY", "FAILURE", null,
                "Users", id.toString(), "invalid_code");
        MonitorAuditFeed.Event e = only(row);
        assertEquals(row.getId().toString(), e.id());
        assertEquals("2026-11-22T10:00:00.123Z", e.at());
        assertEquals("MFA_VERIFY", e.action());
        assertEquals("FAILURE", e.outcome());
        assertEquals("Users", e.entityType());
        assertEquals("203.0.113.9", e.ip());
        assertEquals("Mozilla/5.0", e.userAgent());
        assertEquals("invalid_code", e.reason());
    }

    @Test
    void theAnswerSerialisesInTheContractShapeWithItsNulls() throws Exception {
        when(events.findMonitorPageFromStart(anyInt())).thenReturn(List.of(event(Instant.parse("2026-11-22T10:00:00.123Z"),
                "AUTH_LOGIN", "FAILURE", null, "AuthCredentials", "x@example.com", "invalid_credentials")));
        String json = new ObjectMapper().writeValueAsString(feed.page(null, null, 500));
        for (String field : List.of("\"actorId\":null", "\"actorEmail\":null", "\"actorStaff\":false",
                "\"details\":{}", "\"next\":null", "\"at\":\"2026-11-22T10:00:00.123Z\"")) {
            assertTrue(json.contains(field), field + " missing from " + json);
        }
        assertFalse(json.contains("x@example.com"));
        verify(events).findMonitorPageFromStart(eq(500));
    }
}
