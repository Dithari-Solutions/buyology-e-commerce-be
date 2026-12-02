package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.common.service.EmailService;
import com.buyology.ecommerce.distributor.common.DistributorMailer;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Typed text that goes into an email subject cannot carry a line break (header injection) or run long. */
class ProgrammeMailerTest {

    @Test
    void subjectValuesAreOneShortLine() {
        assertThat(ProgrammeMailer.inline("Acme\r\nBcc: victim@example.com")).isEqualTo("Acme Bcc: victim@example.com");
        assertThat(ProgrammeMailer.inline("a b\tc")).isEqualTo("a b c");
        assertThat(ProgrammeMailer.inline("x".repeat(200))).hasSize(80).endsWith("…");
        assertThat(ProgrammeMailer.inline(null)).isEmpty();
    }

    @Test
    void moneyHasTheCurrencyAndCents() {
        assertThat(ProgrammeMailer.money(new java.math.BigDecimal("12.5"), "USD")).isEqualTo("USD 12.50");
    }

    @Test
    void teamEmailsLeaveOutMembersWhoTurnedTheEventOff() {
        EmailService email = mock(EmailService.class);
        DistributorMailer team = mock(DistributorMailer.class);
        DistributorNotifier notifier = mock(DistributorNotifier.class);
        UUID company = UUID.randomUUID();
        Set<String> network = new LinkedHashSet<>(List.of("owner@x.test", "buyer@x.test"));
        when(team.team(company, Role.OWNER, Role.BUYER)).thenReturn(network);
        when(notifier.keepingEmail(company, "lead_assigned", network)).thenReturn(new LinkedHashSet<>(List.of("owner@x.test")));
        ProgrammeMailer mailer = new ProgrammeMailer(email, team, new DistributorProperties(), new ProgrammeProperties(), notifier);

        mailer.leadAssigned(company, "LD-10001", "Al Barsha Mobile", 48);

        verify(email).sendDistributorEmail(eq("owner@x.test"), anyString(), anyString(), anyString(), anyString(), anyString());
        verify(email, never()).sendDistributorEmail(eq("buyer@x.test"), anyString(), anyString(), anyString(), anyString(),
                anyString());
    }
}
