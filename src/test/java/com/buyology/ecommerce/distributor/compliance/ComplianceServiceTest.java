package com.buyology.ecommerce.distributor.compliance;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.compliance.ComplianceDocument.Kind;
import com.buyology.ecommerce.distributor.compliance.ComplianceDocument.Status;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.DocumentView;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.FileRef;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.ReviewInput;
import com.buyology.ecommerce.distributor.compliance.ComplianceDtos.UploadInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileRepository;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Compliance documents (documents/index.ts): uploads with expiry, Dithari's review, reminders once per state. */
class ComplianceServiceTest {

    static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    static final UUID COMPANY = UUID.randomUUID();
    static final DistributorPrincipal OWNER = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), COMPANY, Role.OWNER,
            "Sara Haddad", null);

    final ComplianceDocumentRepository documents = mock(ComplianceDocumentRepository.class);
    final ProgrammeFileService files = mock(ProgrammeFileService.class);
    final ProgrammeCompanies companies = mock(ProgrammeCompanies.class);
    final ProgrammeMailer mailer = mock(ProgrammeMailer.class);
    ComplianceService service;

    @BeforeEach
    void wire() {
        service = new ComplianceService(documents, mock(ComplianceDocumentEventRepository.class), files,
                mock(ProgrammeFileRepository.class), companies, new ProgrammeProperties(), mailer, mock(ProgrammeNotices.class),
                mock(DistributorAudit.class), mock(StaffCaller.class), Clock.fixed(NOW, ZoneOffset.UTC));
        DistributorCompany company = new DistributorCompany();
        company.setId(COMPANY);
        company.setName("Gulf Distribution");
        company.setStatus(DistributorCompany.Status.ACTIVE);
        when(companies.get(COMPANY)).thenReturn(company);
        when(companies.ref(COMPANY)).thenReturn(new CompanyRef(COMPANY, "Gulf Distribution", "UAE"));
        when(documents.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        when(documents.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    static Consumer<Throwable> code(String expected) {
        return e -> assertThat(((DistributorException) e).getCode()).isEqualTo(expected);
    }

    ComplianceDocument approved(Kind kind, LocalDate expires) {
        ComplianceDocument doc = new ComplianceDocument();
        doc.setCompanyId(COMPANY);
        doc.setKind(kind);
        doc.setStatus(Status.APPROVED);
        doc.setFileId(UUID.randomUUID());
        doc.setExpiresOn(expires);
        doc.setUploadedAt(NOW.minusSeconds(86_400 * 100));
        doc.setUploadedBy("Sara Haddad");
        doc.setReviewedAt(NOW.minusSeconds(86_400 * 98));
        when(documents.findByCompanyIdAndKind(COMPANY, kind)).thenReturn(Optional.of(doc));
        return doc;
    }

    @Test
    void everyKindIsListedAndAMissingOneSaysSo() {
        ComplianceDocument vat = approved(Kind.VAT_CERTIFICATE, LocalDate.of(2026, 12, 17));
        when(documents.findByCompanyId(COMPANY)).thenReturn(List.of(vat));
        List<DocumentView> docs = service.list(COMPANY);
        assertThat(docs).extracting(DocumentView::kind).containsExactly("trade_licence", "vat_certificate", "insurance_certificate",
                "signatory_id", "bank_letter", "code_of_conduct");
        assertThat(docs.get(1).state()).isEqualTo("expiring");
        assertThat(docs.get(1).daysToExpiry()).isEqualTo(18);
        assertThat(docs.get(0).state()).isEqualTo("missing");
    }

    @Test
    void aReplacementKeepsTheApprovedCopyUntilItIsDecided() {
        ComplianceDocument doc = approved(Kind.SIGNATORY_ID, LocalDate.of(2026, 12, 11));
        UUID oldFile = doc.getFileId();
        UUID newFile = UUID.randomUUID();
        assertThatThrownBy(() -> service.upload(OWNER, "signatory_id", new UploadInput(new FileRef(newFile), "2026-11-29")))
                .satisfies(code("document_expiry_past"));
        assertThatThrownBy(() -> service.upload(OWNER, "passport", new UploadInput(new FileRef(newFile), "2031-11-29")))
                .satisfies(code("document_kind_invalid"));
        DocumentView view = service.upload(OWNER, "signatory_id", new UploadInput(new FileRef(newFile), "2031-11-29"));
        assertThat(view.state()).isEqualTo("under_review");
        assertThat(doc.getPreviousFileId()).isEqualTo(oldFile);
        assertThat(doc.getFileId()).isEqualTo(newFile);
        verify(files).attach(COMPANY, List.of(newFile), com.buyology.ecommerce.distributor.programme.files.ProgrammeFile.Purpose.COMPLIANCE_DOCUMENT,
                "COMPLIANCE_DOCUMENT", doc.getId());

        assertThatThrownBy(() -> service.review(COMPANY, "signatory_id", new ReviewInput("rejected", ""))).satisfies(code("reason_required"));
        service.review(COMPANY, "signatory_id", new ReviewInput("approved", null));
        assertThat(doc.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(doc.getPreviousFileId()).isNull();
        assertThatThrownBy(() -> service.review(COMPANY, "signatory_id", new ReviewInput("approved", null))).satisfies(code("final_status"));
    }

    @Test
    void expiryRemindersGoOutOncePerStateAndDate() {
        ComplianceDocument expiring = approved(Kind.VAT_CERTIFICATE, LocalDate.of(2026, 12, 17));
        ComplianceDocument expired = approved(Kind.INSURANCE_CERTIFICATE, LocalDate.of(2026, 11, 23));
        ComplianceDocument fine = approved(Kind.TRADE_LICENCE, LocalDate.of(2027, 6, 1));
        when(documents.findByStatus(Status.APPROVED)).thenReturn(List.of(expiring, expired, fine));
        assertThat(service.remind()).isEqualTo(2);
        assertThat(expiring.getRemindedFor()).isEqualTo("expiring:2026-12-17");
        assertThat(expired.getRemindedFor()).isEqualTo("expired:2026-11-23");
        verify(mailer).documentExpiry(COMPANY, "Gulf Distribution", "insurance certificate", true, 6, "2026-11-23");
        assertThat(service.remind()).isZero();
        verify(mailer, times(2)).documentExpiry(any(), anyString(), anyString(), anyBoolean(), anyLong(), anyString());
    }
}
