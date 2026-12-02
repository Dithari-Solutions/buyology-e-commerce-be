package com.buyology.ecommerce.distributor.target;

import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.ProgrammePurchases;
import com.buyology.ecommerce.distributor.programme.ProgrammePurchases.Totals;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.credit.ProgrammeCreditNotes;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.target.TargetDtos.PastQuarterView;
import com.buyology.ecommerce.distributor.target.TargetDtos.TargetInput;
import com.buyology.ecommerce.distributor.target.TargetDtos.TargetsOverview;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Quarterly targets and their rebates: progress from orders, settlement once, as a credit note. */
class TargetServiceTest {

    static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z"); // 2026-Q4, day 60
    static final UUID COMPANY = UUID.randomUUID();

    final QuarterTargetRepository targets = mock(QuarterTargetRepository.class);
    final RebatePayoutRepository payouts = mock(RebatePayoutRepository.class);
    final ProgrammePurchases purchases = mock(ProgrammePurchases.class);
    final ProgrammeCreditNotes creditNotes = mock(ProgrammeCreditNotes.class);
    final ProgrammeCompanies companies = mock(ProgrammeCompanies.class);
    final ProgrammeMailer mailer = mock(ProgrammeMailer.class);
    TargetService service;

    @BeforeEach
    void wire() {
        service = new TargetService(targets, payouts, purchases, creditNotes, companies, mock(DistributorCatalogItemRepository.class),
                new ProgrammeProperties(), new DistributorProperties(), mailer, mock(ProgrammeNotices.class), mock(DistributorAudit.class),
                mock(StaffCaller.class), Clock.fixed(NOW, ZoneOffset.UTC));
        when(companies.ref(COMPANY)).thenReturn(new CompanyRef(COMPANY, "Gulf Distribution", "UAE"));
        when(payouts.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        when(targets.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    QuarterTarget target(String quarter, String total) {
        QuarterTarget t = new QuarterTarget();
        t.setCompanyId(COMPANY);
        t.setQuarter(quarter);
        t.setTotal(new BigDecimal(total));
        t.setCategoriesJson("{\"Laptops\":40000}");
        when(targets.findByCompanyIdAndQuarter(COMPANY, quarter)).thenReturn(Optional.of(t));
        return t;
    }

    void bought(LocalDate from, LocalDate to, String total) {
        when(purchases.between(COMPANY, from, to)).thenReturn(new Totals(new BigDecimal(total),
                new LinkedHashMap<>(Map.of("Laptops", new BigDecimal("30000"))), 7));
    }

    static Consumer<Throwable> code(String expected) {
        return e -> assertThat(((DistributorException) e).getCode()).isEqualTo(expected);
    }

    @Test
    void theCurrentQuarterProjectsTheRunRate() {
        QuarterTarget current = target("2026-Q4", "100000");
        when(targets.findByCompanyIdOrderByQuarterDesc(COMPANY)).thenReturn(List.of(current));
        bought(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 29), "60000.00");
        TargetsOverview overview = service.overview(COMPANY);
        assertThat(overview.current().daysElapsed()).isEqualTo(60);
        assertThat(overview.current().daysLeft()).isEqualTo(32);
        assertThat(overview.current().tier()).isNull();
        assertThat(overview.current().projectedPurchases()).isEqualByComparingTo("92000.00");
        assertThat(overview.current().projectedTier().ratePercent()).isEqualByComparingTo("1");
        assertThat(overview.current().neededForNextTier()).isEqualByComparingTo("30000.00");
        assertThat(overview.current().categories().get(0).achievementPercent()).isEqualByComparingTo("75.0");
    }

    @Test
    void anEarnedClosedQuarterIsSettledOnceAsACreditNote() {
        target("2026-Q3", "100000");
        bought(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 9, 30), "106100.00");
        when(creditNotes.issue(any())).thenReturn(new ProgrammeCreditNotes.Issued("CN-261129-0042", NOW, new BigDecimal("2122.00"), "USD"));
        TargetDtos.RebatePayoutView payout = service.settle(COMPANY, "2026-Q3");
        assertThat(payout.amount()).isEqualByComparingTo("2122.00");
        assertThat(payout.creditNoteId()).isEqualTo("CN-261129-0042");
        assertThat(payout.ratePercent()).isEqualByComparingTo("2");
        ArgumentCaptor<ProgrammeCreditNotes.Issue> issue = ArgumentCaptor.forClass(ProgrammeCreditNotes.Issue.class);
        verify(creditNotes).issue(issue.capture());
        assertThat(issue.getValue().source()).isEqualTo(ProgrammeCreditNotes.Source.REBATE);
        assertThat(issue.getValue().sourceRef()).isEqualTo(COMPANY + "/2026-Q3");
        verify(mailer).rebateSettled(eq(COMPANY), eq(3), eq(2026), any(), eq("USD"), eq("CN-261129-0042"));

        when(payouts.existsByCompanyIdAndQuarter(COMPANY, "2026-Q3")).thenReturn(true);
        assertThatThrownBy(() -> service.settle(COMPANY, "2026-Q3")).satisfies(code("rebate_settled"));
        assertThatThrownBy(() -> service.set(COMPANY, "2026-Q3", new TargetInput(new BigDecimal("1"), null, null)))
                .satisfies(code("rebate_settled"));
    }

    @Test
    void nothingIsSettledForAnOpenQuarterOrBelowTheFirstTier() {
        target("2026-Q4", "100000");
        assertThatThrownBy(() -> service.settle(COMPANY, "2026-Q4")).satisfies(code("quarter_open"));
        target("2026-Q2", "100000");
        bought(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 6, 30), "89999.99");
        assertThatThrownBy(() -> service.settle(COMPANY, "2026-Q2")).satisfies(code("rebate_nothing_to_settle"));
        assertThatThrownBy(() -> service.settle(COMPANY, "2025-Q1")).satisfies(code("rebate_nothing_to_settle"));
        assertThatThrownBy(() -> service.settle(COMPANY, "2026-Q9")).satisfies(code("quarter_invalid"));
        verify(creditNotes, never()).issue(any());
    }

    @Test
    void aClosingStatementReplacesTheOrderCount() {
        QuarterTarget old = target("2025-Q4", "50000");
        old.setClosingTotal(new BigDecimal("61000"));
        when(targets.findByCompanyIdOrderByQuarterDesc(COMPANY)).thenReturn(List.of(old));
        PastQuarterView past = service.overview(COMPANY).past().get(0);
        assertThat(past.purchases()).isEqualByComparingTo("61000.00");
        assertThat(past.status()).isEqualTo("pending");
        assertThat(past.rebate()).isEqualByComparingTo("1830.00"); // 122% → 3%
        verify(purchases, never()).between(eq(COMPANY), any(), any());
    }

    @Test
    void itemGroupTargetsCannotAddUpToMoreThanTheTotal() {
        assertThatThrownBy(() -> service.set(COMPANY, "2026-Q4", new TargetInput(new BigDecimal("1000"),
                Map.of("Laptops", new BigDecimal("700"), "Phones", new BigDecimal("400")), null))).satisfies(code("target_invalid"));
        assertThatThrownBy(() -> service.set(COMPANY, "2026-Q4", new TargetInput(new BigDecimal("1000"), null,
                new TargetDtos.ClosingInput(new BigDecimal("900"), null)))).satisfies(code("target_invalid"));
        assertThatThrownBy(() -> service.set(COMPANY, "2026-Q4", new TargetInput(new BigDecimal("0.001"), null, null)))
                .satisfies(code("target_invalid"));
    }
}
