package com.buyology.ecommerce.distributor.support;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.agreement.AgreementRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember.Role;
import com.buyology.ecommerce.distributor.company.repository.DistributorMemberRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorShipmentRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorPaymentIntentRepository;
import com.buyology.ecommerce.distributor.programme.ProgrammeCompanies;
import com.buyology.ecommerce.distributor.programme.ProgrammeMailer;
import com.buyology.ecommerce.distributor.programme.ProgrammeProperties;
import com.buyology.ecommerce.distributor.programme.StaffCaller;
import com.buyology.ecommerce.distributor.programme.files.ProgrammeFileService;
import com.buyology.ecommerce.distributor.programme.notice.ProgrammeNotices;
import com.buyology.ecommerce.distributor.support.SupportDtos.LinkInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.MessageInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.NewTicketInput;
import com.buyology.ecommerce.distributor.support.SupportDtos.ResponseView;
import com.buyology.ecommerce.distributor.support.SupportTicket.Status;
import com.buyology.ecommerce.role.repository.RolePermissionRepository;
import com.buyology.ecommerce.role.repository.UserRoleRepository;
import com.buyology.ecommerce.user.domain.Users;
import com.buyology.ecommerce.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Support rules of support/index.ts: response targets, the reopen window, links to the company's own records. */
class SupportServiceTest {

    static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    static final UUID COMPANY = UUID.randomUUID();
    static final DistributorPrincipal LOGISTICS = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), COMPANY,
            Role.LOGISTICS, "Rami", null);

    final DistributorSupportTicketRepository tickets = mock(DistributorSupportTicketRepository.class);
    final SupportMessageRepository messages = mock(SupportMessageRepository.class);
    final DistributorOrderRepository orders = mock(DistributorOrderRepository.class);
    final DistributorMemberRepository members = mock(DistributorMemberRepository.class);
    final UserRepository users = mock(UserRepository.class);
    final DocumentNumbers numbers = mock(DocumentNumbers.class);
    final ProgrammeCompanies companies = mock(ProgrammeCompanies.class);
    SupportService service;

    @BeforeEach
    void wire() {
        service = new SupportService(tickets, messages, mock(SupportEventRepository.class), mock(ProgrammeFileService.class), orders,
                mock(DistributorInvoiceRepository.class), mock(DistributorShipmentRepository.class),
                mock(DistributorBankTransferRepository.class), mock(DistributorPaymentIntentRepository.class),
                mock(AgreementRepository.class), members, users, mock(UserRoleRepository.class), mock(RolePermissionRepository.class),
                companies, numbers, new ProgrammeProperties(), mock(ProgrammeMailer.class), mock(ProgrammeNotices.class),
                mock(DistributorAudit.class), mock(StaffCaller.class), Clock.fixed(NOW, ZoneOffset.UTC));
        when(tickets.saveAndFlush(any())).thenAnswer(i -> {
            SupportTicket t = i.getArgument(0);
            if (t.getId() == null) t.setId(UUID.randomUUID());
            return t;
        });
        when(tickets.save(any())).thenAnswer(i -> i.getArgument(0));
        when(messages.saveAndFlush(any())).thenAnswer(i -> i.getArgument(0));
        when(numbers.next("SUP")).thenReturn("SUP-261129-0003");
        DistributorCompany company = new DistributorCompany();
        company.setId(COMPANY);
        company.setName("Gulf Distribution");
        when(companies.get(COMPANY)).thenReturn(company);
    }

    static Consumer<Throwable> code(String expected) {
        return e -> assertThat(((DistributorException) e).getCode()).isEqualTo(expected);
    }

    SupportTicket ticket(Status status, SupportTicket.Priority priority) {
        SupportTicket t = new SupportTicket();
        t.setId(UUID.randomUUID());
        t.setNumber("SUP-261120-0001");
        t.setCompanyId(COMPANY);
        t.setCreatedByMemberId(LOGISTICS.memberId());
        t.setCreatedByName("Rami");
        t.setCategory(SupportTicket.Category.SHIPMENT);
        t.setPriority(priority);
        t.setSubject("Damaged carton");
        t.setStatus(status);
        t.setCreatedAt(NOW.minus(Duration.ofHours(30)));
        t.setUpdatedAt(NOW.minus(Duration.ofHours(30)));
        when(tickets.findByNumber("SUP-261120-0001")).thenReturn(Optional.of(t));
        return t;
    }

    static SupportMessage message(String sender, Instant at) {
        return new SupportMessage(UUID.randomUUID(), sender, null, null, "x", "hello", at);
    }

    @Test
    void theResponseTargetRunsFromTheDistributorsFirstUnansweredMessage() {
        SupportTicket t = ticket(Status.OPEN, SupportTicket.Priority.HIGH);
        Instant created = t.getCreatedAt();
        List<SupportMessage> thread = List.of(
                message(SupportMessage.DISTRIBUTOR, created),
                message(SupportMessage.DITHARI, created.plus(Duration.ofHours(3))),
                message(SupportMessage.DISTRIBUTOR, created.plus(Duration.ofHours(20))),
                message(SupportMessage.DISTRIBUTOR, created.plus(Duration.ofHours(21))));
        ResponseView response = service.response(t, thread, NOW);
        assertThat(response.hours()).isEqualTo(8);
        assertThat(response.firstResponseHours()).isEqualTo(3.0);
        assertThat(response.dueAt()).isEqualTo(created.plus(Duration.ofHours(28)));
        assertThat(response.overdue()).isTrue();
        t.setStatus(Status.WAITING_ON_YOU);
        assertThat(service.response(t, thread, NOW).dueAt()).isNull();
    }

    @Test
    void aResolvedTicketIsReopenedNotRepliedToAndClosesAfterTheWindow() {
        SupportTicket t = ticket(Status.RESOLVED, SupportTicket.Priority.NORMAL);
        t.setResolvedAt(NOW.minus(Duration.ofDays(2)));
        MessageInput body = new MessageInput("It broke again", List.of());
        assertThatThrownBy(() -> service.reply(LOGISTICS, "SUP-261120-0001", body)).satisfies(code("ticket_resolved"));
        service.reopen(LOGISTICS, "SUP-261120-0001", body);
        assertThat(t.getStatus()).isEqualTo(Status.OPEN);
        assertThat(t.getResolvedAt()).isNull();

        t.setStatus(Status.RESOLVED);
        t.setResolvedAt(NOW.minus(Duration.ofDays(8)));
        assertThatThrownBy(() -> service.reopen(LOGISTICS, "SUP-261120-0001", body)).satisfies(code("ticket_reopen_window"));
        t.setStatus(Status.CLOSED);
        assertThatThrownBy(() -> service.reply(LOGISTICS, "SUP-261120-0001", body)).satisfies(code("ticket_closed"));
    }

    @Test
    void aTicketCanOnlyPointAtTheCompanysOwnRecords() {
        NewTicketInput input = new NewTicketInput("order", "high", "Missing units", "Two units short on delivery",
                new LinkInput("order", "DO-261101-0009"), List.of());
        assertThatThrownBy(() -> service.create(LOGISTICS, input)).satisfies(code("link_not_found"));
        NewTicketInput bad = new NewTicketInput("order", "high", "Missing units", "Two units short on delivery",
                new LinkInput("order", "../../etc"), List.of());
        assertThatThrownBy(() -> service.create(LOGISTICS, bad)).satisfies(code("invalid_input"));
        NewTicketInput tooMany = new NewTicketInput("other", "low", "Question", "A question about the catalog", null,
                List.of(new SupportDtos.FileRef(UUID.randomUUID()), new SupportDtos.FileRef(UUID.randomUUID()),
                        new SupportDtos.FileRef(UUID.randomUUID()), new SupportDtos.FileRef(UUID.randomUUID())));
        assertThatThrownBy(() -> service.create(LOGISTICS, tooMany)).satisfies(code("proof_too_many"));
    }

    @Test
    void ticketsAreAssignedOnlyToDithariStaff() {
        ticket(Status.OPEN, SupportTicket.Priority.LOW);
        UUID memberUser = UUID.randomUUID();
        Users distributorLogin = new Users();
        distributorLogin.setId(memberUser);
        distributorLogin.setUserType(Users.UserType.ADMIN);
        when(users.findById(memberUser)).thenReturn(Optional.of(distributorLogin));
        when(members.findByUserId(memberUser)).thenReturn(Optional.of(new DistributorMember()));
        assertThatThrownBy(() -> service.assign("SUP-261120-0001", memberUser)).satisfies(code("assignee_invalid"));
        assertThatThrownBy(() -> service.assign("SUP-261120-0001", UUID.randomUUID())).satisfies(code("assignee_invalid"));
    }
}
