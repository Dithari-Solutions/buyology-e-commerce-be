package com.buyology.ecommerce.distributor.reseller;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.ProgrammeTerritory;
import com.buyology.ecommerce.distributor.programme.SkuDirectory;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.reseller.DistributorReseller.PriceLevel;
import com.buyology.ecommerce.distributor.reseller.DistributorReseller.Status;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.InviteInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.PriceLevelView;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.PriceLevelsInput;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.ReasonInput;
import com.buyology.ecommerce.distributor.sellout.SellOutData;
import com.buyology.ecommerce.distributor.sellout.SellOutLineRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The network rules of resellers/index.ts and invite.ts, on the server. */
class ResellerServiceTest {

    static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    static final UUID COMPANY = UUID.randomUUID();
    static final DistributorPrincipal OWNER = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), COMPANY, Role.OWNER,
            "Sara Haddad", null);

    final DistributorResellerRepository resellers = mock(DistributorResellerRepository.class);
    final ResellerEventRepository events = mock(ResellerEventRepository.class);
    final ResellerPriceLevelRepository levels = mock(ResellerPriceLevelRepository.class);
    final DistributorMemberRepository members = mock(DistributorMemberRepository.class);
    final SellOutLineRepository sellOutLines = mock(SellOutLineRepository.class);
    final ProgrammeTerritory territory = mock(ProgrammeTerritory.class);
    final ProgrammeCompanies companies = mock(ProgrammeCompanies.class);
    final ProgrammeMailer mailer = mock(ProgrammeMailer.class);
    final ProgrammeNotices notices = mock(ProgrammeNotices.class);
    final UUID managerId = UUID.randomUUID();
    ResellerService service;

    @BeforeEach
    void wire() {
        service = new ResellerService(resellers, mock(ResellerNoteRepository.class), events, levels, members, sellOutLines,
                mock(SellOutData.class), mock(SkuDirectory.class), territory, companies, new ProgrammeProperties(),
                new DistributorProperties(), mailer, notices, mock(DistributorAudit.class), Clock.fixed(NOW, ZoneOffset.UTC));
        when(territory.of(COMPANY)).thenReturn(List.of("AE", "OM"));
        DistributorMember manager = new DistributorMember();
        manager.setId(managerId);
        manager.setCompanyId(COMPANY);
        manager.setName("Omar Khalil");
        manager.setEmail("omar@gulf.example");
        manager.setStatus(DistributorMember.Status.ACTIVE);
        when(members.findByIdAndCompanyId(managerId, COMPANY)).thenReturn(Optional.of(manager));
        DistributorCompany company = new DistributorCompany();
        company.setId(COMPANY);
        company.setName("Gulf Distribution");
        when(companies.get(COMPANY)).thenReturn(company);
        when(resellers.saveAndFlush(any())).thenAnswer(i -> {
            DistributorReseller r = i.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });
        when(resellers.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    InviteInput invite(String company, String email, String country) {
        return new InviteInput(company, "Tariq Mahmoud", email, "+971 52 771 0934", "Dubai", country, "level_2", managerId.toString());
    }

    static Consumer<Throwable> code(String expected) {
        return e -> assertThat(((DistributorException) e).getCode()).isEqualTo(expected);
    }

    DistributorReseller existing(Status status) {
        DistributorReseller r = new DistributorReseller();
        r.setId(UUID.randomUUID());
        r.setCompanyId(COMPANY);
        r.setCompanyName("Al Noor Trading");
        r.setCity("Dubai");
        r.setCountry("AE");
        r.setStatus(status);
        r.setPriceLevel(PriceLevel.LEVEL_1);
        r.setAccountManagerId(managerId);
        r.setContactsJson("[{\"id\":\"c1\",\"name\":\"Huda\",\"title\":\"\",\"email\":\"huda@alnoor.example\",\"phone\":\"+97150000000\",\"primary\":true}]");
        r.setAddressesJson("[]");
        r.setInviteEmail("huda@alnoor.example");
        r.setInviteSendCount(1);
        r.setInviteLastSentAt(NOW.minus(Duration.ofHours(1)));
        when(resellers.findByIdAndCompanyId(r.getId(), COMPANY)).thenReturn(Optional.of(r));
        when(resellers.findByCompanyIdOrderByCompanyNameAsc(COMPANY)).thenReturn(List.of(r));
        return r;
    }

    @Test
    void anInviteIsARecordAndAnEmailToTheResellersContact() {
        service.invite(OWNER, invite("Capital Computers", "Ali@Capital.example", "om"));
        ArgumentCaptor<DistributorReseller> saved = ArgumentCaptor.forClass(DistributorReseller.class);
        verify(resellers).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(Status.INVITED);
        assertThat(saved.getValue().getCountry()).isEqualTo("OM");
        assertThat(saved.getValue().getInviteSendCount()).isEqualTo(1);
        verify(mailer).resellerInvite(eq("Ali@Capital.example"), eq("Tariq Mahmoud"), eq("Gulf Distribution"), eq("Omar Khalil"),
                eq("omar@gulf.example"), any());
    }

    @Test
    void invitesStayInsideTheTerritoryAndTheNetworkHasNoDuplicates() {
        existing(Status.ACTIVE);
        assertThatThrownBy(() -> service.invite(OWNER, invite("Riyadh Mobile", "x@riyadh.example", "SA"))).satisfies(code("territory_invalid"));
        assertThatThrownBy(() -> service.invite(OWNER, invite(" al noor trading ", "new@x.example", "AE"))).satisfies(code("reseller_exists"));
        assertThatThrownBy(() -> service.invite(OWNER, invite("Other Name", "HUDA@alnoor.example", "AE"))).satisfies(code("reseller_exists"));
        assertThatThrownBy(() -> service.invite(OWNER, invite("X", "x@x.example", "AE"))).satisfies(code("invalid_input"));
        assertThatThrownBy(() -> service.invite(OWNER, new InviteInput("Capital", "Ali", "ali@c.example", "12", "Dubai", "AE",
                "level_1", UUID.randomUUID().toString()))).satisfies(code("invalid_input"));
        verify(mailer, never()).resellerInvite(anyString(), anyString(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    void anAccountManagerMustBeAnActiveTeamMember() {
        assertThatThrownBy(() -> service.invite(OWNER, new InviteInput("Capital Computers", "Ali", "ali@c.example", "+971 50 123 4567",
                "Dubai", "AE", "level_1", UUID.randomUUID().toString()))).satisfies(code("member_not_found"));
    }

    @Test
    void theDailyInviteCapStopsBulkSending() {
        when(resellers.countByCompanyIdAndCreatedAtAfter(eq(COMPANY), any())).thenReturn((long) ResellerService.DAILY_INVITES);
        assertThatThrownBy(() -> service.invite(OWNER, invite("Capital Computers", "ali@c.example", "AE"))).satisfies(code("invite_limit"));
    }

    @Test
    void resendingWaitsTenMinutesAndStopsAfterFiveSends() {
        DistributorReseller r = existing(Status.INVITED);
        r.setInviteLastSentAt(NOW.minus(Duration.ofMinutes(3)));
        assertThatThrownBy(() -> service.resendInvite(OWNER, r.getId())).satisfies(code("invite_cooldown"));
        r.setInviteLastSentAt(NOW.minus(Duration.ofMinutes(30)));
        r.setInviteSendCount(5);
        assertThatThrownBy(() -> service.resendInvite(OWNER, r.getId())).satisfies(code("invite_limit"));
        r.setInviteSendCount(2);
        service.resendInvite(OWNER, r.getId());
        assertThat(r.getInviteSendCount()).isEqualTo(3);
        r.setStatus(Status.ACTIVE);
        assertThatThrownBy(() -> service.resendInvite(OWNER, r.getId())).satisfies(code("not_invited"));
    }

    @Test
    void suspendingNeedsAnActiveResellerAndAReason() {
        DistributorReseller r = existing(Status.INVITED);
        assertThatThrownBy(() -> service.suspend(OWNER, r.getId(), new ReasonInput("late"))).satisfies(code("reason_required"));
        assertThatThrownBy(() -> service.suspend(OWNER, r.getId(), new ReasonInput("Unpaid invoices"))).satisfies(code("not_active"));
        r.setStatus(Status.ACTIVE);
        service.suspend(OWNER, r.getId(), new ReasonInput("Unpaid invoices"));
        assertThat(r.getStatus()).isEqualTo(Status.SUSPENDED);
        assertThat(r.getSuspensionReason()).isEqualTo("Unpaid invoices");
        service.reactivate(OWNER, r.getId(), new ReasonInput("Paid in full"));
        assertThat(r.getStatus()).isEqualTo(Status.ACTIVE);
        assertThatThrownBy(() -> service.reactivate(OWNER, r.getId(), new ReasonInput("Paid in full"))).satisfies(code("not_suspended"));
    }

    @Test
    void aResellerNamedInSellOutReportsStaysOnRecord() {
        DistributorReseller r = existing(Status.ACTIVE);
        when(sellOutLines.existsByResellerId(r.getId())).thenReturn(true);
        assertThatThrownBy(() -> service.delete(OWNER, r.getId())).satisfies(code("reseller_in_use"));
        verify(resellers, never()).delete(any());
    }

    @Test
    void priceLevelsAreThreeSaneDiscounts() {
        assertThatThrownBy(() -> service.setPriceLevels(OWNER, new PriceLevelsInput(List.of(
                new PriceLevelView("level_1", new BigDecimal("5")), new PriceLevelView("level_2", new BigDecimal("10"))))))
                .satisfies(code("price_levels_invalid"));
        assertThatThrownBy(() -> service.setPriceLevels(OWNER, new PriceLevelsInput(List.of(
                new PriceLevelView("level_1", new BigDecimal("5")), new PriceLevelView("level_1", new BigDecimal("10")),
                new PriceLevelView("level_3", new BigDecimal("15")))))).satisfies(code("price_levels_invalid"));
        assertThatThrownBy(() -> service.setPriceLevels(OWNER, new PriceLevelsInput(List.of(
                new PriceLevelView("level_1", new BigDecimal("5")), new PriceLevelView("level_2", new BigDecimal("10.555")),
                new PriceLevelView("level_3", new BigDecimal("95")))))).satisfies(code("price_levels_invalid"));
        assertThat(service.discounts(COMPANY)).containsEntry(PriceLevel.LEVEL_2, new BigDecimal("10"));
    }

    @Test
    void exportedCellsCannotRunAsSpreadsheetFormulas() {
        assertThat(ResellerService.csvCell("=HYPERLINK(\"x\")")).isEqualTo("\"'=HYPERLINK(\"\"x\"\")\"");
        assertThat(ResellerService.csvCell("+971 50")).isEqualTo("'+971 50");
        assertThat(ResellerService.csvCell("Al Noor, Dubai")).isEqualTo("\"Al Noor, Dubai\"");
        assertThat(ResellerService.csvCell(null)).isEmpty();
    }
}
