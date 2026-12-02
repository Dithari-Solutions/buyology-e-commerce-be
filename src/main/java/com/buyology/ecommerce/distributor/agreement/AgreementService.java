package com.buyology.ecommerce.distributor.agreement;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.AdminAgreementView;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.AgreementInput;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.AgreementView;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.AmendmentInput;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.AmendmentView;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.ChangeRequestInput;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.CommitmentView;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.ContactView;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.FullView;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.PaymentTermsView;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.RenewalView;
import com.buyology.ecommerce.distributor.agreement.AgreementDtos.RequestView;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.SignedUrlView;
import com.buyology.ecommerce.distributor.payment.PaymentDtos.StoredFileView;
import com.buyology.ecommerce.distributor.programme.ProgrammeCalendar;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeInput;
import com.buyology.ecommerce.distributor.programme.ProgrammeJson;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.Territory;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFile;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.support.SupportDtos.LinkInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.NewTicketInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.TicketView;
import com.buyology.ecommerce.distributor.support.SupportService;
import com.buyology.ecommerce.distributor.support.SupportTicket;
import com.buyology.ecommerce.distributor.target.TargetService;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Each distributor's agreement with Dithari (the dashboard's {@code agreement/index.ts}): Dithari records the terms,
 * the signed PDF and amendments; the distributor reads them, sees the renewal notice and annual commitment, and asks
 * for a renewal or an amendment through a support ticket.
 */
@Service
public class AgreementService {

    static final Pattern NUMBER = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9\\-/]{2,39}$");
    private static final TypeReference<List<ContactView>> CONTACTS = new TypeReference<>() {};
    private static final BigDecimal MAX_COMMITMENT = new BigDecimal("1000000000");

    private final AgreementRepository agreements;
    private final AgreementAmendmentRepository amendments;
    private final AgreementRequestRepository requests;
    private final ProgrammeFileService files;
    private final SupportService support;
    private final TargetService targets;
    private final ProgrammeCompanies companies;
    private final DistributorAudit audit;
    private final StaffCaller staff;
    private final Clock clock;

    @Autowired
    public AgreementService(AgreementRepository agreements, AgreementAmendmentRepository amendments,
                            AgreementRequestRepository requests, ProgrammeFileService files, SupportService support,
                            TargetService targets, ProgrammeCompanies companies, DistributorAudit audit, StaffCaller staff) {
        this(agreements, amendments, requests, files, support, targets, companies, audit, staff, Clock.systemUTC());
    }

    AgreementService(AgreementRepository agreements, AgreementAmendmentRepository amendments, AgreementRequestRepository requests,
                     ProgrammeFileService files, SupportService support, TargetService targets, ProgrammeCompanies companies,
                     DistributorAudit audit, StaffCaller staff, Clock clock) {
        this.agreements = agreements;
        this.amendments = amendments;
        this.requests = requests;
        this.files = files;
        this.support = support;
        this.targets = targets;
        this.companies = companies;
        this.audit = audit;
        this.staff = staff;
        this.clock = clock;
    }

    // ── distributor ──────────────────────────────────────────────────────────────

    /** The company's agreement with its renewal and commitment figures, or null when none is recorded yet. */
    @Transactional(readOnly = true)
    public FullView view(UUID companyId) {
        return agreements.findByCompanyId(companyId).map(a -> full(companies.get(companyId), a)).orElse(null);
    }

    /** Raises a renewal or amendment request as a support ticket linked to the agreement, and records it. */
    @Transactional
    public TicketView requestChange(DistributorPrincipal me, ChangeRequestInput input) {
        DistributorAgreement agreement = agreements.findByCompanyId(me.companyId())
                .orElseThrow(() -> DistributorException.notFound("agreement_not_found", "Dithari has not recorded your agreement yet"));
        String kind = input == null || input.kind() == null ? "" : input.kind().trim().toLowerCase(Locale.ROOT);
        if (!kind.equals("renewal") && !kind.equals("amendment")) throw DistributorException.invalid("kind", "Choose renewal or amendment");
        String subject = ProgrammeInput.text(input.subject(), 5, 120, "subject");
        String message = ProgrammeInput.text(input.message(), 10, 4000, "message");
        SupportTicket ticket = support.open(me, new NewTicketInput("account_agreement", "normal", subject, message,
                new LinkInput("agreement", agreement.getNumber()), List.of()), true);
        requests.save(new AgreementRequest(agreement.getId(), ticket.getId(), ticket.getNumber(), kind, clock.instant(), me.name()));
        audit.success("DISTRIBUTOR_AGREEMENT_REQUEST", "DistributorAgreement", agreement.getNumber(), "kind", kind,
                "ticket", ticket.getNumber());
        return support.get(me.companyId(), ticket.getNumber());
    }

    @Transactional(readOnly = true)
    public SignedUrlView fileUrl(UUID companyId, UUID fileId) {
        DistributorAgreement agreement = agreements.findByCompanyId(companyId).orElseThrow(DistributorException::notFound);
        Set<UUID> amendmentIds = new HashSet<>();
        amendments.findByAgreementId(agreement.getId()).forEach(a -> amendmentIds.add(a.getId()));
        return files.url(companyId, fileId, file -> file.belongsTo(ProgrammeFile.OWNER_AGREEMENT, agreement.getId())
                || (ProgrammeFile.OWNER_AMENDMENT.equals(file.getOwnerType()) && amendmentIds.contains(file.getOwnerId())));
    }

    // ── Dithari ──────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AdminAgreementView> adminList(UUID companyId) {
        List<DistributorAgreement> found = companyId == null ? agreements.findAllByOrderByUpdatedAtDesc()
                : agreements.findByCompanyId(companyId).map(List::of).orElse(List.of());
        Map<UUID, CompanyRef> refs = companies.refs(found.stream().map(DistributorAgreement::getCompanyId).toList());
        List<AdminAgreementView> out = new ArrayList<>();
        for (DistributorAgreement agreement : found) {
            FullView view = full(companies.get(agreement.getCompanyId()), agreement);
            out.add(new AdminAgreementView(refs.get(agreement.getCompanyId()), view.agreement(), view));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public AdminAgreementView adminGet(UUID companyId) {
        DistributorCompany company = companies.get(companyId);
        DistributorAgreement agreement = agreements.findByCompanyId(companyId)
                .orElseThrow(() -> DistributorException.notFound("agreement_not_found", "No agreement is recorded for this distributor"));
        FullView view = full(company, agreement);
        return new AdminAgreementView(companies.ref(companyId), view.agreement(), view);
    }

    /** Records or replaces the agreement's terms; its signed PDF, amendments and requests stay. */
    @Transactional
    public AdminAgreementView save(UUID companyId, AgreementInput input) {
        companies.get(companyId);
        if (input == null) throw DistributorException.invalid("number", "Fill in the agreement");
        String number = input.number() == null ? "" : input.number().trim();
        if (!NUMBER.matcher(number).matches()) throw DistributorException.invalid("number", "Use 3 to 40 letters, digits, - or /");
        agreements.findByNumberIgnoreCase(number).ifPresent(other -> {
            if (!other.getCompanyId().equals(companyId)) {
                throw DistributorException.conflict("agreement_number_taken", "Another distributor's agreement has this number");
            }
        });
        Instant signedAt = null;
        if (input.signedAt() != null && !input.signedAt().isBlank()) {
            try {
                signedAt = Instant.parse(input.signedAt().trim());
            } catch (DateTimeParseException e) {
                throw DistributorException.invalid("signedAt", "Use an ISO-8601 time such as 2026-01-15T09:00:00Z");
            }
        }
        List<String> territory = territory(input.territory());
        Map<String, String> exclusivity = exclusivity(input.exclusivity());
        List<String> brands = names(input.brands(), 100, "brands");
        List<String> categories = names(input.categories(), 50, "categories");
        LocalDate start = ProgrammeInput.date(input.startDate(), "startDate");
        LocalDate end = ProgrammeInput.date(input.endDate(), "endDate");
        if (!end.isAfter(start)) throw DistributorException.invalid("endDate", "The end date must be after the start date");
        int renewal = range(input.renewalTermMonths(), 0, 120, "renewalTermMonths");
        int notice = range(input.noticeDays(), 0, 365, "noticeDays");
        BigDecimal commitment = input.annualCommitment();
        if (commitment == null || commitment.signum() < 0 || commitment.compareTo(MAX_COMMITMENT) > 0 || !Money.hasCents(commitment)) {
            throw DistributorException.invalid("annualCommitment", "Enter the annual commitment (0 or more, two decimals at most)");
        }
        String note = ProgrammeInput.optional(input.paymentTermsNote(), 500, "paymentTermsNote");
        List<ContactView> contacts = contacts(input.contacts());

        DistributorAgreement agreement = agreements.findByCompanyId(companyId).orElseGet(DistributorAgreement::new);
        boolean created = agreement.getId() == null;
        agreement.setCompanyId(companyId);
        agreement.setNumber(number);
        agreement.setSignedAt(signedAt);
        agreement.setTerritoryJson(ProgrammeJson.write(territory));
        agreement.setExclusivityJson(ProgrammeJson.write(exclusivity));
        agreement.setBrandsJson(ProgrammeJson.write(brands));
        agreement.setCategoriesJson(ProgrammeJson.write(categories));
        agreement.setStartDate(start);
        agreement.setEndDate(end);
        agreement.setRenewalTermMonths(renewal);
        agreement.setNoticeDays(notice);
        agreement.setAnnualCommitment(Money.of(commitment));
        agreement.setPaymentTermsNote(note);
        agreement.setContactsJson(ProgrammeJson.write(contacts));
        agreement.setUpdatedByName(staff.displayName());
        DistributorAgreement saved = agreements.saveAndFlush(agreement);
        audit.success(created ? "DISTRIBUTOR_AGREEMENT_CREATE" : "DISTRIBUTOR_AGREEMENT_UPDATE", "DistributorAgreement",
                saved.getNumber(), "companyId", companyId, "territory", String.join(",", territory));
        return adminGet(companyId);
    }

    @Transactional
    public AdminAgreementView uploadSignedFile(UUID companyId, MultipartFile upload) {
        DistributorAgreement agreement = existing(companyId);
        ProgrammeFile file = files.upload(companyId, null, staff.userId(), upload, ProgrammeFile.Purpose.AGREEMENT);
        files.attach(companyId, List.of(file.getId()), ProgrammeFile.Purpose.AGREEMENT, ProgrammeFile.OWNER_AGREEMENT, agreement.getId());
        agreement.setSignedFileId(file.getId());
        agreement.setUpdatedByName(staff.displayName());
        agreements.save(agreement);
        audit.success("DISTRIBUTOR_AGREEMENT_FILE", "DistributorAgreement", agreement.getNumber(), "file", file.getId());
        return adminGet(companyId);
    }

    @Transactional
    public AdminAgreementView addAmendment(UUID companyId, AmendmentInput input) {
        DistributorAgreement agreement = existing(companyId);
        int next = amendments.findByAgreementId(agreement.getId()).stream()
                .mapToInt(a -> {
                    try {
                        return Integer.parseInt(a.getCode().replace("AMD-", ""));
                    } catch (NumberFormatException e) {
                        return 0;
                    }
                }).max().orElse(0) + 1;
        AgreementAmendment amendment = new AgreementAmendment();
        amendment.setAgreementId(agreement.getId());
        amendment.setCode(String.format("AMD-%02d", next));
        apply(amendment, input);
        amendments.saveAndFlush(amendment);
        audit.success("DISTRIBUTOR_AGREEMENT_AMENDMENT", "DistributorAgreement", agreement.getNumber(), "amendment", amendment.getCode());
        return adminGet(companyId);
    }

    @Transactional
    public AdminAgreementView updateAmendment(UUID companyId, String code, AmendmentInput input) {
        AgreementAmendment amendment = amendment(existing(companyId), code);
        apply(amendment, input);
        amendments.save(amendment);
        audit.success("DISTRIBUTOR_AGREEMENT_AMENDMENT_UPDATE", "DistributorAgreementAmendment", amendment.getId(), "code", amendment.getCode());
        return adminGet(companyId);
    }

    @Transactional
    public AdminAgreementView deleteAmendment(UUID companyId, String code) {
        AgreementAmendment amendment = amendment(existing(companyId), code);
        amendments.delete(amendment);
        audit.success("DISTRIBUTOR_AGREEMENT_AMENDMENT_DELETE", "DistributorAgreementAmendment", amendment.getId(), "code", amendment.getCode());
        return adminGet(companyId);
    }

    @Transactional
    public AdminAgreementView uploadAmendmentFile(UUID companyId, String code, MultipartFile upload) {
        AgreementAmendment amendment = amendment(existing(companyId), code);
        ProgrammeFile file = files.upload(companyId, null, staff.userId(), upload, ProgrammeFile.Purpose.AGREEMENT);
        files.attach(companyId, List.of(file.getId()), ProgrammeFile.Purpose.AGREEMENT, ProgrammeFile.OWNER_AMENDMENT, amendment.getId());
        amendment.setFileId(file.getId());
        amendments.save(amendment);
        audit.success("DISTRIBUTOR_AGREEMENT_AMENDMENT_FILE", "DistributorAgreementAmendment", amendment.getId(), "file", file.getId());
        return adminGet(companyId);
    }

    // ── figures ──────────────────────────────────────────────────────────────────

    private FullView full(DistributorCompany company, DistributorAgreement agreement) {
        LocalDate today = ProgrammeCalendar.today(clock);
        int year = today.getYear();
        BigDecimal purchases = targets.yearPurchases(company.getId(), year, today);
        LocalDate noticeDeadline = agreement.getEndDate().minusDays(agreement.getNoticeDays());
        LocalDate yearEnd = LocalDate.of(year, 12, 31);
        BigDecimal amount = Money.of(agreement.getAnnualCommitment());
        BigDecimal percent = amount.signum() > 0
                ? purchases.multiply(new BigDecimal("100")).divide(amount, 1, RoundingMode.HALF_UP) : BigDecimal.ZERO.setScale(1);
        return new FullView(agreementView(agreement),
                new PaymentTermsView(company.getPaymentTermDays() == null ? 30 : company.getPaymentTermDays(), Money.of(company.getCreditLimit())),
                new RenewalView(agreement.getEndDate().plusDays(1), noticeDeadline, ProgrammeCalendar.daysBetween(today, noticeDeadline),
                        ProgrammeCalendar.daysBetween(today, agreement.getEndDate())),
                new CommitmentView(year, amount, purchases, percent, Money.max(amount.subtract(purchases), Money.ZERO), yearEnd,
                        ProgrammeCalendar.daysBetween(today, yearEnd)));
    }

    private AgreementView agreementView(DistributorAgreement agreement) {
        List<AgreementAmendment> list = amendments.findByAgreementIdOrderByEffectiveDateDescCodeDesc(agreement.getId());
        List<AmendmentView> amendmentViews = list.stream().map(a -> new AmendmentView(a.getCode(), a.getEffectiveDate(), a.getTitle(),
                a.getSummary(), files.viewOf(a.getFileId()))).toList();
        List<RequestView> requestViews = requests.findByAgreementIdOrderByRequestedAtDesc(agreement.getId()).stream()
                .map(r -> new RequestView(r.getTicketNumber(), r.getKind(), r.getRequestedAt(), r.getByName())).toList();
        StoredFileView signed = files.viewOf(agreement.getSignedFileId());
        return new AgreementView(agreement.getNumber(), agreement.getSignedAt(), signed,
                ProgrammeJson.strings(agreement.getTerritoryJson()), ProgrammeJson.stringMap(agreement.getExclusivityJson()),
                ProgrammeJson.strings(agreement.getBrandsJson()), ProgrammeJson.strings(agreement.getCategoriesJson()),
                agreement.getStartDate(), agreement.getEndDate(), agreement.getRenewalTermMonths(), agreement.getNoticeDays(),
                Money.of(agreement.getAnnualCommitment()), agreement.getPaymentTermsNote(),
                ProgrammeJson.read(agreement.getContactsJson(), CONTACTS, new ArrayList<>()), amendmentViews, requestViews);
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private DistributorAgreement existing(UUID companyId) {
        return agreements.findByCompanyId(companyId)
                .orElseThrow(() -> DistributorException.notFound("agreement_not_found", "Record the agreement first"));
    }

    private AgreementAmendment amendment(DistributorAgreement agreement, String code) {
        return amendments.findByAgreementIdAndCode(agreement.getId(), code == null ? "" : code.trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> DistributorException.notFound("amendment_not_found", "That amendment was not found"));
    }

    private static void apply(AgreementAmendment amendment, AmendmentInput input) {
        if (input == null) throw DistributorException.invalid("title", "Fill in the amendment");
        amendment.setEffectiveDate(ProgrammeInput.date(input.effectiveDate(), "effectiveDate"));
        amendment.setTitle(ProgrammeInput.text(input.title(), 3, 120, "title"));
        amendment.setSummary(ProgrammeInput.text(input.summary(), 3, 2000, "summary"));
    }

    private static List<String> territory(List<String> input) {
        Set<String> out = new LinkedHashSet<>();
        if (input != null) {
            for (String code : input) {
                String c = Territory.alpha2(code);
                if (c == null) throw DistributorException.badRequest("territory_invalid", "Use ISO country codes such as AE or OM");
                out.add(c);
            }
        }
        if (out.isEmpty() || out.size() > 30) throw DistributorException.badRequest("territory_invalid", "Name 1 to 30 countries");
        return new ArrayList<>(out);
    }

    private static Map<String, String> exclusivity(Map<String, String> input) {
        Map<String, String> out = new LinkedHashMap<>();
        if (input == null) return out;
        if (input.size() > 50) throw DistributorException.invalid("exclusivity", "At most 50 categories");
        input.forEach((category, value) -> {
            String name = category == null ? "" : category.trim();
            String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
            if (name.isEmpty() || name.length() > 140) throw DistributorException.invalid("exclusivity", "A category name is empty or too long");
            if (!v.equals("exclusive") && !v.equals("non_exclusive")) {
                throw DistributorException.invalid("exclusivity", "Use exclusive or non_exclusive");
            }
            out.put(name, v);
        });
        return out;
    }

    private static List<String> names(List<String> input, int max, String field) {
        Set<String> out = new LinkedHashSet<>();
        if (input != null) {
            for (String value : input) {
                String v = value == null ? "" : value.trim();
                if (v.isEmpty() || v.length() > 140) throw DistributorException.invalid(field, "A name is empty or too long");
                out.add(v);
            }
        }
        if (out.size() > max) throw DistributorException.invalid(field, "At most " + max + " entries");
        return new ArrayList<>(out);
    }

    private static List<ContactView> contacts(List<ContactView> input) {
        List<ContactView> out = new ArrayList<>();
        if (input == null) return out;
        if (input.size() > 10) throw DistributorException.invalid("contacts", "At most 10 contacts");
        for (int i = 0; i < input.size(); i++) {
            ContactView c = input.get(i);
            String field = "contacts." + i + ".";
            String role = c == null || c.role() == null ? "" : c.role().trim().toLowerCase(Locale.ROOT);
            if (!role.equals("account_manager") && !role.equals("finance")) {
                throw DistributorException.invalid(field + "role", "Use account_manager or finance");
            }
            out.add(new ContactView(role, ProgrammeInput.text(c.name(), 2, 80, field + "name"),
                    ProgrammeInput.email(c.email(), field + "email"), ProgrammeInput.phone(c.phone(), field + "phone")));
        }
        return out;
    }

    private static int range(Integer value, int min, int max, String field) {
        if (value == null || value < min || value > max) throw DistributorException.invalid(field, field + " must be " + min + " to " + max);
        return value;
    }
}
