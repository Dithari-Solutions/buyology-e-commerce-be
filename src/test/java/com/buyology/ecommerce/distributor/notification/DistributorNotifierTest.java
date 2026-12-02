package com.buyology.ecommerce.distributor.notification;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The feed: one entry per active recipient of the company, email only for those who keep it on. */
class DistributorNotifierTest {

    private final DistributorNotificationRepository notifications = mock(DistributorNotificationRepository.class);
    private final DistributorNotificationPrefRepository prefs = mock(DistributorNotificationPrefRepository.class);
    private final DistributorMemberRepository members = mock(DistributorMemberRepository.class);
    private final DistributorNotifier notifier = new DistributorNotifier(notifications, prefs, members, new ObjectMapper(),
            mock(com.buyology.ecommerce.distributor.common.DistributorAudit.class));

    private final UUID companyId = UUID.randomUUID();

    private DistributorMember member(String email, DistributorMember.Status status, UUID company) throws Exception {
        DistributorMember m = new DistributorMember();
        set(m, "id", UUID.randomUUID());
        set(m, "companyId", company);
        set(m, "email", email);
        set(m, "status", status);
        set(m, "role", DistributorMember.Role.OWNER);
        return m;
    }

    private static void set(Object target, String field, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.set(target, value);
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyActiveRecipientGetsAnEntryAndOptedOutOnesNoEmail() throws Exception {
        DistributorMember keeps = member("a@x.test", DistributorMember.Status.ACTIVE, companyId);
        DistributorMember optedOut = member("b@x.test", DistributorMember.Status.ACTIVE, companyId);
        DistributorMember disabled = member("c@x.test", DistributorMember.Status.DISABLED, companyId);
        DistributorMember stranger = member("d@x.test", DistributorMember.Status.ACTIVE, UUID.randomUUID());
        when(members.findByIdIn(anyCollection())).thenReturn(List.of(keeps, optedOut, disabled, stranger));
        when(prefs.findByEventAndMemberIdIn(eq("order_shipped"), anyCollection()))
                .thenReturn(List.of(new DistributorNotificationPref(optedOut.getId(), "order_shipped", false)));

        Set<String> emails = notifier.fanOut(companyId, "order_shipped",
                DistributorNotifier.params("orderId", "DO-1", "carrier", "Aramex", "missing", null), "/orders/DO-1",
                List.of(keeps.getId(), optedOut.getId(), disabled.getId(), stranger.getId()));

        assertThat(emails).containsExactly("a@x.test");
        ArgumentCaptor<List<DistributorNotification>> rows = ArgumentCaptor.forClass(List.class);
        verify(notifications).saveAll(rows.capture());
        assertThat(rows.getValue()).extracting(DistributorNotification::getMemberId)
                .containsExactlyInAnyOrder(keeps.getId(), optedOut.getId());
        assertThat(rows.getValue().get(0).getParamsJson()).isEqualTo("{\"orderId\":\"DO-1\",\"carrier\":\"Aramex\"}");
    }

    @Test
    void programmeEmailsLeaveOutMembersWhoTurnedTheEventOff() throws Exception {
        DistributorMember keeps = member("a@x.test", DistributorMember.Status.ACTIVE, companyId);
        DistributorMember optedOut = member("B@x.test", DistributorMember.Status.ACTIVE, companyId);
        when(members.findByCompanyIdOrderByCreatedAtAsc(companyId)).thenReturn(List.of(keeps, optedOut));
        when(prefs.findByEventAndMemberIdIn(eq("lead_assigned"), anyCollection()))
                .thenReturn(List.of(new DistributorNotificationPref(optedOut.getId(), "lead_assigned", false)));

        // Addresses match members case-insensitively; one that is no member (a staff mailbox) is kept.
        assertThat(notifier.keepingEmail(companyId, "lead_assigned", List.of("a@x.test", "b@x.test", "staff@dithari.test")))
                .containsExactly("a@x.test", "staff@dithari.test");
    }

    @Test
    void aFailedPreferenceReadKeepsEveryAddress() {
        when(members.findByCompanyIdOrderByCreatedAtAsc(companyId)).thenThrow(new IllegalStateException("database down"));
        assertThat(notifier.keepingEmail(companyId, "lead_assigned", List.of("a@x.test"))).containsExactly("a@x.test");
    }

    @Test
    void noRecipientsWritesNothing() {
        assertThat(notifier.fanOut(companyId, "order_paid", Map.of(), "/orders", List.of())).isEmpty();
        verify(notifications, never()).saveAll(anyList());
    }

    @Test
    void preferencesListEveryEventOnByDefaultAndRefuseUnknownOnes() throws Exception {
        DistributorMember me = member("me@x.test", DistributorMember.Status.ACTIVE, companyId);
        DistributorPrincipal principal = new DistributorPrincipal(UUID.randomUUID(), me.getId(), companyId,
                DistributorMember.Role.OWNER, "Me", null);
        when(members.findByIdAndCompanyId(me.getId(), companyId)).thenReturn(Optional.of(me));
        when(prefs.findByMemberId(me.getId())).thenReturn(List.of(new DistributorNotificationPref(me.getId(), "rma_updated", false)));

        var view = notifier.prefs(principal);
        assertThat(view.email().address()).isEqualTo("me@x.test");
        assertThat(view.events()).containsKeys(DistributorNotifier.EVENTS.toArray(String[]::new));
        assertThat(view.events().get("order_placed").email()).isTrue();
        assertThat(view.events().get("rma_updated").email()).isFalse();
        assertThat(view.events().values()).allSatisfy(c -> assertThat(c.whatsapp()).isFalse());

        assertThatThrownBy(() -> notifier.savePrefs(principal, new DistributorNotifier.PrefsInput(
                Map.of("not_an_event", new DistributorNotifier.ChannelInput(true, null)))))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getDetails()).containsEntry("field", "events"));
    }
}
