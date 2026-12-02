package com.buyology.ecommerce.distributor.sellout;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.SkuDirectory;
import com.buyology.ecommerce.distributor.programme.SkuDirectory.SkuFacts;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileRepository;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.reseller.ResellerService;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.CommentInput;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.DraftLine;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.ReportInput;
import com.buyology.ecommerce.distributor.sellout.SellOutDtos.ReportView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The report lifecycle of sell-out/index.ts: periods, deadlines, the lock, submission, Dithari's review, reminders. */
class SellOutServiceTest {

    // 29 Nov 2026, 14:00 in Dubai: the current period is November (due 5 Dec).
    static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    static final UUID COMPANY = UUID.randomUUID();
    static final DistributorPrincipal LOGISTICS = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), COMPANY,
            Role.LOGISTICS, "Rami", null);

    final SellOutReportRepository reports = mock(SellOutReportRepository.class);
    final SellOutLineRepository lines = mock(SellOutLineRepository.class);
    final SellOutEventRepository events = mock(SellOutEventRepository.class);
    final SkuDirectory skus = mock(SkuDirectory.class);
    final DistributorCompanyRepository companyRepository = mock(DistributorCompanyRepository.class);
    final ProgrammeCompanies companies = mock(ProgrammeCompanies.class);
    final ProgrammeMailer mailer = mock(ProgrammeMailer.class);
    final ProgrammeNotices notices = mock(ProgrammeNotices.class);
    final List<SellOutReport> stored = new ArrayList<>();
    final DistributorCompany company = new DistributorCompany();
    SellOutService service;

    @BeforeEach
    void wire() {
        ResellerService resellers = mock(ResellerService.class);
        service = new SellOutService(reports, lines, events, mock(ProgrammeFileService.class), mock(ProgrammeFileRepository.class),
                resellers, skus, companies, companyRepository, new ProgrammeProperties(), mailer, notices,
                mock(DistributorAudit.class), mock(StaffCaller.class), Clock.fixed(NOW, ZoneOffset.UTC));
        company.setId(COMPANY);
        company.setName("Gulf Distribution");
        company.setStatus(DistributorCompany.Status.ACTIVE);
        company.setCreatedAt(Instant.parse("2026-08-10T08:00:00Z"));
        when(companyRepository.findById(COMPANY)).thenReturn(Optional.of(company));
        when(companyRepository.findAllByOrderByNameAsc()).thenReturn(List.of(company));
        when(companies.get(COMPANY)).thenReturn(company);
        when(skus.lookup(any())).thenAnswer(i -> new HashMap<>(Map.of("dth-a", new SkuFacts("DTH-A", "Laptop", "Laptops", new BigDecimal("500")))));
        when(reports.findByCompanyIdOrderByPeriodDesc(COMPANY)).thenAnswer(i -> new ArrayList<>(stored));
        when(reports.saveAndFlush(any())).thenAnswer(i -> {
            SellOutReport r = i.getArgument(0);
            if (r.getId() == null) {
                r.setId(UUID.randomUUID());
                stored.add(r);
            }
            return r;
        });
        when(reports.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    SellOutReport report(String period, SellOutReport.Status status) {
        SellOutReport r = new SellOutReport();
        r.setId(UUID.randomUUID());
        r.setCompanyId(COMPANY);
        r.setPeriod(period);
        r.setStatus(status);
        r.setUpdatedBy("Rami");
        stored.add(r);
        when(reports.findByCompanyIdAndPeriod(COMPANY, period)).thenReturn(Optional.of(r));
        return r;
    }

    static Consumer<Throwable> code(String expected) {
        return e -> assertThat(((DistributorException) e).getCode()).isEqualTo(expected);
    }

    static ReportInput input(DraftLine... lines) {
        return new ReportInput(List.of(lines), null);
    }

    @Test
    void periodsRunFromTheMonthTheCompanyJoinedToTheCurrentOne() {
        List<ReportView> all = service.list(COMPANY);
        assertThat(all).extracting(ReportView::period).containsExactly("2026-11", "2026-10", "2026-09", "2026-08");
        assertThat(all.get(0).isCurrent()).isTrue();
        assertThat(all.get(0).dueDate()).isEqualTo("2026-12-05");
        assertThat(all.get(0).overdue()).isFalse();
        assertThat(all.get(1).overdue()).as("October was due 5 Nov").isTrue();
        assertThatThrownBy(() -> service.get(COMPANY, "2026-12")).satisfies(code("period_invalid"));
        assertThatThrownBy(() -> service.get(COMPANY, "2026-07")).satisfies(code("period_invalid"));
        assertThatThrownBy(() -> service.get(COMPANY, "Nov")).satisfies(code("period_invalid"));
    }

    @Test
    void aReportWithProblemsIsRefusedWithEachProblem() {
        assertThatThrownBy(() -> service.submit(LOGISTICS, "2026-11", input(new DraftLine("NOPE", "1", "0", "", null))))
                .isInstanceOfSatisfying(DistributorException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("sell_out_invalid");
                    assertThat((List<?>) e.getDetails().get("problems")).hasSize(1);
                });
        assertThatThrownBy(() -> service.submit(LOGISTICS, "2026-11", input(new DraftLine("", "", "", "", null))))
                .satisfies(code("sell_out_empty"));
        verify(lines, never()).save(any());
    }

    @Test
    void aSubmittedReportIsLockedUntilDithariAsksForACorrection() {
        ReportView submitted = service.submit(LOGISTICS, "2026-10", input(new DraftLine("dth-a", "12", "30", "", null)));
        assertThat(submitted.status()).isEqualTo("submitted");
        assertThat(submitted.late()).as("first submitted after 5 Nov").isTrue();
        verify(lines).save(any(SellOutReportLine.class));
        verify(mailer).staffSellOutSubmitted("Gulf Distribution", "October 2026", false);
        assertThatThrownBy(() -> service.saveDraft(LOGISTICS, "2026-10", input())).satisfies(code("sell_out_locked"));

        SellOutReport record = stored.get(0);
        when(reports.findByCompanyIdAndPeriod(COMPANY, "2026-10")).thenReturn(Optional.of(record));
        assertThatThrownBy(() -> service.requestCorrection(COMPANY, "2026-10", new CommentInput("bad"))).satisfies(code("comment_required"));
        service.requestCorrection(COMPANY, "2026-10", new CommentInput("Stock on hand for DTH-A looks too high"));
        assertThat(record.getStatus()).isEqualTo(SellOutReport.Status.NEEDS_CORRECTION);
        verify(notices).publish(eq(COMPANY), any(), any(), eq("sell_out_correction"), any(), eq("/sell-out/2026-10"));
        ReportView reopened = service.get(COMPANY, "2026-10");
        assertThat(reopened.editable()).isTrue();
        assertThat(reopened.correctionDueAt()).isEqualTo(record.getDecidedAt().plus(Duration.ofDays(5)));
        assertThat(reopened.overdue()).isFalse();
        assertThatThrownBy(() -> service.accept(COMPANY, "2026-10")).satisfies(code("final_status"));
    }

    @Test
    void remindersGoOutOncePerPeriodAndState() {
        report("2026-10", SellOutReport.Status.DRAFT).setDraftJson("[]");
        when(notices.firstTime(eq(COMPANY), anyString(), anyString(), any())).thenReturn(true, true, true, true, false);
        int sent = service.remind();
        // September, August and October are overdue; November is due in 6 days (inside the 7-day window).
        assertThat(sent).isEqualTo(4);
        verify(mailer).sellOutDue(COMPANY, "2026-11", "November 2026", "2026-12-05");
        verify(mailer, times(3)).sellOutOverdue(eq(COMPANY), anyString(), anyString(), anyString());
        verify(mailer, never()).staffSellOutSubmitted(anyString(), anyString(), anyBoolean());
    }
}
