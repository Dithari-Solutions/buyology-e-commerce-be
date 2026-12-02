package com.buyology.ecommerce.distributor.mdf;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.ClaimDecisionInput;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.ClaimInput;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.DecisionInput;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.FileRef;
import com.buyology.ecommerce.distributor.mdf.MdfDtos.RequestInput;
import com.buyology.ecommerce.distributor.programme.ProgrammeAdminGuards;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeLock;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.credit.ProgrammeCreditNotes;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.target.TargetService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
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

/** Marketing funds (mdf/index.ts): requests against the available fund, claims after the activity, paid claims. */
class MdfServiceTest {

    static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    static final UUID COMPANY = UUID.randomUUID();
    static final DistributorPrincipal BUYER = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), COMPANY, Role.BUYER,
            "Omar Khalil", null);

    final MdfRequestRepository requests = mock(MdfRequestRepository.class);
    final TargetService targets = mock(TargetService.class);
    final ProgrammeFileService files = mock(ProgrammeFileService.class);
    final ProgrammeCreditNotes creditNotes = mock(ProgrammeCreditNotes.class);
    final ProgrammeCompanies companies = mock(ProgrammeCompanies.class);
    final ProgrammeLock lock = mock(ProgrammeLock.class);
    final DocumentNumbers numbers = mock(DocumentNumbers.class);
    final StaffCaller staff = mock(StaffCaller.class);
    MdfService service;

    @BeforeEach
    void wire() {
        service = new MdfService(requests, mock(MdfEventRepository.class), targets, files, creditNotes, companies, lock, numbers,
                new ProgrammeProperties(), new DistributorProperties(), mock(ProgrammeMailer.class), mock(ProgrammeNotices.class),
                mock(DistributorAudit.class), staff, Clock.fixed(NOW, ZoneOffset.UTC));
        when(targets.yearPurchases(eq(COMPANY), eq(2026), any())).thenReturn(new BigDecimal("100000.00")); // fund 1,000.00
        when(numbers.next("MDF")).thenReturn("MDF-261129-0007");
        when(requests.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        when(requests.save(any())).thenAnswer(i -> i.getArgument(0));
        DistributorCompany company = new DistributorCompany();
        company.setId(COMPANY);
        company.setName("Gulf Distribution");
        when(companies.get(COMPANY)).thenReturn(company);
    }

    static Consumer<Throwable> code(String expected) {
        return e -> assertThat(((DistributorException) e).getCode()).isEqualTo(expected);
    }

    static RequestInput input(String date, String amount, boolean submit) {
        return new RequestInput("digital_ads", "Back to school campaign", date, new BigDecimal(amount),
                "Social ads for the new laptops in September", submit);
    }

    MdfRequest stored(MdfRequest.Status status, String planned) {
        MdfRequest r = new MdfRequest();
        r.setId(UUID.randomUUID());
        r.setNumber("MDF-261001-0001");
        r.setCompanyId(COMPANY);
        r.setFundYear(2026);
        r.setStatus(status);
        r.setTitle("Trade show");
        r.setPlannedDate(LocalDate.parse(planned));
        r.setAmount(new BigDecimal("500.00"));
        r.setApprovedAmount(new BigDecimal("400.00"));
        r.setActivityType(MdfRequest.ActivityType.EVENT);
        r.setDescription("A stand at the trade show");
        when(requests.findByNumber("MDF-261001-0001")).thenReturn(Optional.of(r));
        return r;
    }

    @Test
    void submittingChecksTheDateAndTheAvailableFundUnderTheCompanyLock() {
        assertThatThrownBy(() -> service.save(BUYER, null, input("2026-11-28", "100", true))).satisfies(code("mdf_date_past"));
        assertThatThrownBy(() -> service.save(BUYER, null, input("2027-01-02", "100", true))).satisfies(code("mdf_date_after_expiry"));
        assertThatThrownBy(() -> service.save(BUYER, null, input("2026-12-10", "1000.01", true))).satisfies(code("mdf_over_available"));
        verify(lock, org.mockito.Mockito.atLeastOnce()).acquire(ProgrammeLock.MDF, COMPANY);
        MdfDtos.RequestView ok = service.save(BUYER, null, input("2026-12-10", "1000.00", true));
        assertThat(ok.status()).isEqualTo("submitted");
        assertThat(ok.id()).isEqualTo("MDF-261129-0007");
        // A draft reserves nothing and is not checked against the fund.
        assertThat(service.save(BUYER, null, input("2026-11-01", "9999", false)).status()).isEqualTo("draft");
    }

    @Test
    void onlyADraftCanBeChanged() {
        stored(MdfRequest.Status.SUBMITTED, "2026-12-01");
        assertThatThrownBy(() -> service.save(BUYER, "MDF-261001-0001", input("2026-12-10", "10", false))).satisfies(code("mdf_not_editable"));
        assertThatThrownBy(() -> service.deleteDraft(BUYER, "MDF-261001-0001")).satisfies(code("mdf_not_editable"));
    }

    @Test
    void aClaimComesAfterTheActivityWithinTheApprovedAmountAndWithProof() {
        MdfRequest early = stored(MdfRequest.Status.PRE_APPROVED, "2026-12-15");
        List<FileRef> proof = List.of(new FileRef(UUID.randomUUID()));
        String results = "120 leads and 14 orders from the stand";
        assertThatThrownBy(() -> service.claim(BUYER, "MDF-261001-0001", new ClaimInput(new BigDecimal("300"), proof, results)))
                .satisfies(code("mdf_claim_too_early"));
        early.setPlannedDate(LocalDate.of(2026, 11, 20));
        assertThatThrownBy(() -> service.claim(BUYER, "MDF-261001-0001", new ClaimInput(new BigDecimal("400.01"), proof, results)))
                .satisfies(code("mdf_over_approved"));
        assertThatThrownBy(() -> service.claim(BUYER, "MDF-261001-0001", new ClaimInput(new BigDecimal("300"), List.of(), results)))
                .satisfies(code("proof_required"));
        List<FileRef> six = List.of(new FileRef(UUID.randomUUID()), new FileRef(UUID.randomUUID()), new FileRef(UUID.randomUUID()),
                new FileRef(UUID.randomUUID()), new FileRef(UUID.randomUUID()), new FileRef(UUID.randomUUID()));
        assertThatThrownBy(() -> service.claim(BUYER, "MDF-261001-0001", new ClaimInput(new BigDecimal("300"), six, results)))
                .satisfies(code("proof_too_many"));
        service.claim(BUYER, "MDF-261001-0001", new ClaimInput(new BigDecimal("380"), proof, results));
        assertThat(early.getStatus()).isEqualTo(MdfRequest.Status.CLAIM_SUBMITTED);
        verify(files).attach(eq(COMPANY), any(), any(), eq("MDF_CLAIM"), eq(early.getId()));
    }

    @Test
    void payingAClaimNeedsThePaymentsPermissionAndIssuesACreditNote() {
        MdfRequest r = stored(MdfRequest.Status.CLAIM_SUBMITTED, "2026-11-20");
        r.setClaimSubmittedAt(NOW);
        r.setClaimActualAmount(new BigDecimal("380.00"));
        when(staff.has(ProgrammeAdminGuards.PAYMENTS)).thenReturn(false);
        assertThatThrownBy(() -> service.decideClaim("MDF-261001-0001", new ClaimDecisionInput("approved", null))).satisfies(code("forbidden"));
        verify(creditNotes, never()).issue(any());
        when(staff.has(ProgrammeAdminGuards.PAYMENTS)).thenReturn(true);
        when(creditNotes.issue(any())).thenReturn(new ProgrammeCreditNotes.Issued("CN-261129-0050", NOW, new BigDecimal("380.00"), "USD"));
        service.decideClaim("MDF-261001-0001", new ClaimDecisionInput("approved", null));
        assertThat(r.getStatus()).isEqualTo(MdfRequest.Status.CLAIM_APPROVED);
        assertThat(r.getCreditNoteNumber()).isEqualTo("CN-261129-0050");
        when(staff.has(ProgrammeAdminGuards.PROGRAMME)).thenReturn(true);
        assertThatThrownBy(() -> service.decideClaim("MDF-261001-0001", new ClaimDecisionInput("rejected", "Not eligible")))
                .satisfies(code("final_status"));
    }

    @Test
    void rejectingAClaimIsAProgrammeDecisionNotAPaymentsOne() {
        MdfRequest r = stored(MdfRequest.Status.CLAIM_SUBMITTED, "2026-11-20");
        r.setClaimSubmittedAt(NOW);
        r.setClaimActualAmount(new BigDecimal("380.00"));
        when(staff.has(ProgrammeAdminGuards.PAYMENTS)).thenReturn(true);
        when(staff.has(ProgrammeAdminGuards.PROGRAMME)).thenReturn(false);
        assertThatThrownBy(() -> service.decideClaim("MDF-261001-0001", new ClaimDecisionInput("rejected", "Not eligible")))
                .satisfies(code("forbidden"));
        assertThat(r.getStatus()).isEqualTo(MdfRequest.Status.CLAIM_SUBMITTED);

        when(staff.has(ProgrammeAdminGuards.PROGRAMME)).thenReturn(true);
        service.decideClaim("MDF-261001-0001", new ClaimDecisionInput("rejected", "Not eligible"));
        assertThat(r.getStatus()).isEqualTo(MdfRequest.Status.CLAIM_REJECTED);
        verify(creditNotes, never()).issue(any());
    }

    @Test
    void decliningOrRejectingNeedsAReasonAndDraftsStayPrivate() {
        stored(MdfRequest.Status.SUBMITTED, "2026-12-01");
        assertThatThrownBy(() -> service.decide("MDF-261001-0001", new DecisionInput("declined", " ", null))).satisfies(code("reason_required"));
        assertThatThrownBy(() -> service.decide("MDF-261001-0001", new DecisionInput("pre_approved", null, new BigDecimal("600"))))
                .satisfies(code("invalid_input"));
        stored(MdfRequest.Status.DRAFT, "2026-12-01");
        assertThatThrownBy(() -> service.adminGet("MDF-261001-0001")).satisfies(code("not_found"));
    }
}
