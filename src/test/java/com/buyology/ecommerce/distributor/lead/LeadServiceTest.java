package com.buyology.ecommerce.distributor.lead;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.lead.DistributorLead.Kind;
import com.buyology.ecommerce.distributor.lead.DistributorLead.Status;
import com.buyology.ecommerce.distributor.lead.LeadDtos.AdminLeadView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.AssignmentView;
import com.buyology.ecommerce.distributor.lead.LeadDtos.ConvertInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.ReasonInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.ReassignInput;
import com.buyology.ecommerce.distributor.lead.LeadDtos.StepInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.CompanyRef;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.reseller.DistributorReseller;
import com.buyology.ecommerce.distributor.reseller.DistributorResellerRepository;
import com.buyology.ecommerce.distributor.reseller.ResellerDtos.InviteInput;
import com.buyology.ecommerce.distributor.reseller.ResellerService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The lead rules of leads/index.ts: the response window, the pipeline, conversion, reassignment, reminders. */
class LeadServiceTest {

    static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    static final UUID COMPANY = UUID.randomUUID();
    static final UUID OTHER_COMPANY = UUID.randomUUID();
    static final DistributorPrincipal OWNER = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), COMPANY, Role.OWNER,
            "Sara Haddad", null);

    final DistributorLeadRepository leads = mock(DistributorLeadRepository.class);
    final LeadEventRepository events = mock(LeadEventRepository.class);
    final LeadNoteRepository notes = mock(LeadNoteRepository.class);
    final DistributorResellerRepository resellers = mock(DistributorResellerRepository.class);
    final ResellerService resellerService = mock(ResellerService.class);
    final ProgrammeCompanies companies = mock(ProgrammeCompanies.class);
    final ProgrammeMailer mailer = mock(ProgrammeMailer.class);
    final ProgrammeNotices notices = mock(ProgrammeNotices.class);
    final StaffCaller staff = mock(StaffCaller.class);
    final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    final ProgrammeProperties props = new ProgrammeProperties();
    LeadService service;

    @BeforeEach
    void wire() {
        service = new LeadService(leads, events, notes, resellers, resellerService, companies, props, mailer, notices,
                mock(DistributorAudit.class), staff, jdbc, Clock.fixed(NOW, ZoneOffset.UTC));
        DistributorCompany company = new DistributorCompany();
        company.setId(COMPANY);
        company.setName("Gulf Distribution");
        company.setStatus(DistributorCompany.Status.ACTIVE);
        when(companies.get(any())).thenReturn(company);
        when(leads.save(any())).thenAnswer(i -> i.getArgument(0));
        when(leads.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
    }

    DistributorLead lead(Status status, Instant respondBy) {
        DistributorLead lead = new DistributorLead();
        lead.setId(UUID.randomUUID());
        lead.setNumber("LD-10001");
        lead.setCompanyId(COMPANY);
        lead.setKind(Kind.RESELLER_APPLICATION);
        lead.setSource(DistributorLead.Source.WEBSITE);
        lead.setLeadCompany("Al Barsha Mobile");
        lead.setContactName("Tariq");
        lead.setEmail("tariq@example.com");
        lead.setPhone("+971 52 771 0934");
        lead.setCity("Dubai");
        lead.setCountry("AE");
        lead.setInterestCategories("[\"Phones\"]");
        lead.setInterestUnits(80);
        lead.setInterestFrequency(DistributorLead.Frequency.MONTHLY);
        lead.setMessage("Two shops");
        lead.setStatus(status);
        lead.setAssignedAt(respondBy.minus(Duration.ofHours(48)));
        lead.setRespondBy(respondBy);
        when(leads.findByNumber("LD-10001")).thenReturn(Optional.of(lead));
        return lead;
    }

    @Test
    void acceptingAfterTheDeadlineIsRecordedAsLate() {
        DistributorLead lead = lead(Status.NEW, NOW.minus(Duration.ofHours(2)));
        service.accept(OWNER, "LD-10001");
        assertThat(lead.getStatus()).isEqualTo(Status.ACCEPTED);
        ArgumentCaptor<LeadEvent> event = ArgumentCaptor.forClass(LeadEvent.class);
        verify(events).save(event.capture());
        assertThat(event.getValue().getKind()).isEqualTo("accepted");
        assertThat(event.getValue().isLate()).isTrue();
        assertThatThrownBy(() -> service.accept(OWNER, "LD-10001"))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("lead_answered"));
    }

    @Test
    void anotherCompanysLeadIsNotFound() {
        lead(Status.NEW, NOW.plus(Duration.ofHours(5))).setCompanyId(OTHER_COMPANY);
        assertThatThrownBy(() -> service.accept(OWNER, "LD-10001"))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("not_found"));
    }

    @Test
    void decliningForAnOtherReasonNeedsAFewWordsAndTellsDithari() {
        lead(Status.NEW, NOW.plus(Duration.ofHours(5)));
        assertThatThrownBy(() -> service.decline(OWNER, "LD-10001", new ReasonInput("other", " ")))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("reason_required"));
        service.decline(OWNER, "LD-10001", new ReasonInput("outside_territory", null));
        verify(mailer).staffLeadDeclined("Gulf Distribution", "LD-10001", "Al Barsha Mobile", "outside_territory");
    }

    @Test
    void thePipelineMovesOneStepAtATime() {
        DistributorLead lead = lead(Status.ACCEPTED, NOW.plus(Duration.ofHours(5)));
        assertThatThrownBy(() -> service.advance(OWNER, "LD-10001", new StepInput("qualified")))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("lead_step"));
        service.advance(OWNER, "LD-10001", new StepInput("contacted"));
        assertThat(lead.getStatus()).isEqualTo(Status.CONTACTED);
        assertThatThrownBy(() -> service.convert(OWNER, "LD-10001", new ConvertInput(true, "level_1", UUID.randomUUID().toString())))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("lead_step"));
    }

    @Test
    void aResellerApplicationAlwaysBecomesAnInviteLinkedToTheLead() {
        DistributorLead lead = lead(Status.QUALIFIED, NOW.plus(Duration.ofHours(5)));
        DistributorReseller reseller = new DistributorReseller();
        reseller.setId(UUID.randomUUID());
        when(resellerService.createInvite(eq(OWNER), any(), eq("LD-10001"))).thenReturn(reseller);
        String manager = UUID.randomUUID().toString();
        service.convert(OWNER, "LD-10001", new ConvertInput(false, "level_2", manager));
        ArgumentCaptor<InviteInput> invite = ArgumentCaptor.forClass(InviteInput.class);
        verify(resellerService).createInvite(eq(OWNER), invite.capture(), eq("LD-10001"));
        assertThat(invite.getValue().company()).isEqualTo("Al Barsha Mobile");
        assertThat(invite.getValue().priceLevel()).isEqualTo("level_2");
        assertThat(invite.getValue().accountManagerId()).isEqualTo(manager);
        assertThat(lead.getStatus()).isEqualTo(Status.CONVERTED);
        assertThat(lead.getResellerId()).isEqualTo(reseller.getId());
    }

    @Test
    void aCustomerEnquiryConvertsWithoutAResellerUnlessAsked() {
        DistributorLead lead = lead(Status.QUALIFIED, NOW.plus(Duration.ofHours(5)));
        lead.setKind(Kind.CUSTOMER_ENQUIRY);
        service.convert(OWNER, "LD-10001", new ConvertInput(false, null, null));
        verify(resellerService, never()).createInvite(any(), any(), anyString());
        assertThat(lead.getStatus()).isEqualTo(Status.CONVERTED);
    }

    @Test
    void reassigningGivesAFreshWindowButNeverMovesAConvertedLead() {
        DistributorLead lead = lead(Status.DECLINED, NOW.minus(Duration.ofHours(10)));
        lead.setReminderSentAt(NOW.minus(Duration.ofHours(20)));
        DistributorCompany other = new DistributorCompany();
        other.setId(OTHER_COMPANY);
        other.setStatus(DistributorCompany.Status.ACTIVE);
        when(companies.active(OTHER_COMPANY)).thenReturn(other);
        service.reassign("LD-10001", new ReassignInput(OTHER_COMPANY, "Closer to their shops"));
        assertThat(lead.getCompanyId()).isEqualTo(OTHER_COMPANY);
        assertThat(lead.getStatus()).isEqualTo(Status.NEW);
        assertThat(lead.getRespondBy()).isEqualTo(NOW.plus(Duration.ofHours(48)));
        assertThat(lead.getReminderSentAt()).isNull();
        verify(mailer).leadAssigned(OTHER_COMPANY, "LD-10001", "Al Barsha Mobile", 48);

        lead.setStatus(Status.CONVERTED);
        assertThatThrownBy(() -> service.reassign("LD-10001", new ReassignInput(COMPANY, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("lead_converted"));
    }

    @Test
    void reminderAndOverdueNoticesGoOutOncePerAssignment() {
        DistributorLead dueSoon = lead(Status.NEW, NOW.plus(Duration.ofMinutes(5 * 60 + 10)));
        DistributorLead overdue = lead(Status.NEW, NOW.minus(Duration.ofMinutes(1)));
        overdue.setNumber("LD-10002");
        when(leads.findByStatusAndRespondByBefore(eq(Status.NEW), any())).thenReturn(java.util.List.of(dueSoon, overdue));
        assertThat(service.remind()).isEqualTo(2);
        verify(mailer).leadDueSoon(COMPANY, "LD-10001", "Al Barsha Mobile", 6);
        verify(mailer).leadOverdue(COMPANY, "Gulf Distribution", "LD-10002", "Al Barsha Mobile");
        assertThat(service.remind()).isZero();
        verify(mailer, times(1)).leadDueSoon(any(), anyString(), anyString(), anyLong());
    }

    @Test
    void theStaffViewKeepsTheBusinessNameAndListsEachAssignment() throws Exception {
        DistributorLead lead = lead(Status.NEW, NOW.plus(Duration.ofHours(30)));
        Instant first = NOW.minus(Duration.ofHours(60));
        Instant second = NOW.minus(Duration.ofHours(18));
        when(events.findByLeadIdInOrderByOccurredAtAsc(any())).thenReturn(List.of(
                new LeadEvent(lead.getId(), OTHER_COMPANY, "assigned", first, "Dithari"),
                new LeadEvent(lead.getId(), OTHER_COMPANY, "declined", first.plus(Duration.ofHours(2)), "Omar"),
                new LeadEvent(lead.getId(), COMPANY, "assigned", second, "Dithari")));
        when(companies.refs(any())).thenReturn(Map.of(
                COMPANY, new CompanyRef(COMPANY, "Gulf Distribution", "AE"),
                OTHER_COMPANY, new CompanyRef(OTHER_COMPANY, "Sharjah Trading", "AE")));

        AdminLeadView view = service.adminGet("LD-10001");

        assertThat(view.distributor().name()).isEqualTo("Gulf Distribution");
        assertThat(view.assignments()).extracting(AssignmentView::companyName).containsExactly("Sharjah Trading", "Gulf Distribution");
        assertThat(view.assignments()).extracting(AssignmentView::status).containsExactly("declined", "new");
        assertThat(view.assignments().get(0).respondBy()).isEqualTo(first.plus(Duration.ofHours(props.getLeadResponseHours())));
        assertThat(view.assignments().get(1).respondBy()).isEqualTo(lead.getRespondBy());

        // One "company" key: the lead's business name. The distributor used to be a second "company" key, and a
        // browser keeps only the last of two, so every lead showed the distributor in place of its business name.
        String json = new ObjectMapper().findAndRegisterModules().writeValueAsString(view);
        assertThat(json.split("\"company\":", -1)).hasSize(2);
        JsonNode tree = new ObjectMapper().readTree(json);
        assertThat(tree.get("company").asText()).isEqualTo("Al Barsha Mobile");
        assertThat(tree.get("distributor").get("name").asText()).isEqualTo("Gulf Distribution");
    }
}
