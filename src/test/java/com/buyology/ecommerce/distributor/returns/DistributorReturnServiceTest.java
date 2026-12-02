package com.buyology.ecommerce.distributor.returns;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNote;
import com.buyology.ecommerce.distributor.billing.DistributorCreditNoteService;
import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.DistributorPolicyProperties;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import com.buyology.ecommerce.distributor.order.service.DistributorStockLock;
import com.buyology.ecommerce.distributor.returns.DistributorReturnService.NewReturnInput;
import com.buyology.ecommerce.distributor.returns.DistributorReturnService.SettleInput;
import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.store.repository.CountryRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Returns: what may be returned, and settling with a credit note on the return's own invoice first. */
class DistributorReturnServiceTest {

    private final DistributorReturnRepository returns = mock(DistributorReturnRepository.class);
    private final DistributorReturnEventRepository events = mock(DistributorReturnEventRepository.class);
    private final DistributorReturnPhotoRepository photos = mock(DistributorReturnPhotoRepository.class);
    private final DistributorOrderService orderService = mock(DistributorOrderService.class);
    private final DistributorOrderRepository orders = mock(DistributorOrderRepository.class);
    private final DistributorOrderLineRepository orderLines = mock(DistributorOrderLineRepository.class);
    private final DistributorInvoiceRepository invoices = mock(DistributorInvoiceRepository.class);
    private final DistributorCreditNoteService creditNotes = mock(DistributorCreditNoteService.class);
    private final DocumentNumbers numbers = mock(DocumentNumbers.class);
    private final DistributorPolicyProperties policy = new DistributorPolicyProperties();
    private final DistributorReturnService service = new DistributorReturnService(returns, events, photos, orderService, orders,
            orderLines, invoices, creditNotes, mock(DistributorAllocationService.class), mock(DistributorCompanyRepository.class),
            mock(CountryRepository.class), mock(ContaboObjectService.class), mock(DistributorStockLock.class), numbers, policy,
            mock(DistributorNotifier.class), mock(DistributorCommerceMailer.class), mock(DistributorAudit.class), new ObjectMapper());

    private final UUID companyId = UUID.randomUUID();
    private final DistributorOrder order = new DistributorOrder();
    private final DistributorOrderLine line = new DistributorOrderLine();
    private final DistributorPrincipal logistics = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), companyId,
            DistributorMember.Role.LOGISTICS, "Khalid", null);

    @BeforeEach
    void setUp() {
        order.setId(UUID.randomUUID());
        order.setNumber("DO-261101-0042");
        order.setCompanyId(companyId);
        order.setStatus(DistributorOrderStatus.DELIVERED);
        order.setDeliveredAt(Instant.now().minus(Duration.ofDays(3)));
        order.setCurrency("USD");
        line.setId(UUID.randomUUID());
        line.setOrderId(order.getId());
        line.setKind(DistributorOrderLine.Kind.PRODUCT);
        line.setCatalogItemId(UUID.randomUUID());
        line.setSku("LAPTOP-1");
        line.setName("Laptop");
        line.setQuantity(10);
        line.setUnitPrice(new BigDecimal("900.00"));
        when(orderService.find(companyId, "DO-261101-0042")).thenReturn(order);
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));
        when(orderLines.findByOrderIdInOrderByPositionAsc(List.of(order.getId()))).thenReturn(List.of(line));
        when(returns.findByOrderId(order.getId())).thenReturn(List.of());
        when(returns.save(any(DistributorReturn.class))).thenAnswer(call -> {
            DistributorReturn r = call.getArgument(0);
            if (r.getId() == null) r.setId(UUID.randomUUID());
            return r;
        });
        when(numbers.next("RMA")).thenReturn("RMA-261129-0001");
        when(events.findByReturnIdInOrderByOccurredAtAsc(anyCollection())).thenReturn(List.of());
        when(photos.findByReturnIdInOrderByCreatedAtAsc(anyCollection())).thenReturn(List.of());
        when(orders.findByIdIn(anyCollection())).thenReturn(List.of(order));
    }

    private NewReturnInput input(int quantity, String reason, List<String> serials) {
        return new NewReturnInput("DO-261101-0042", "product:" + line.getCatalogItemId(), quantity, serials, reason,
                "Screen flickers", "credit_note", List.of());
    }

    @Test
    void aDeliveredLineCanBeReturned() {
        var rma = service.create(logistics, input(2, "dead_on_arrival", List.of("SN-1", "SN-2")));
        assertThat(rma.status()).isEqualTo("requested");
        assertThat(rma.quantity()).isEqualTo(2);
        assertThat(rma.serials()).containsExactly("SN-1", "SN-2");
        assertThat(rma.unitPrice()).isEqualByComparingTo("900.00");
    }

    @Test
    void onlyDeliveredOrdersAndInsideTheirWindows() {
        order.setStatus(DistributorOrderStatus.SHIPPED);
        assertThatThrownBy(() -> service.create(logistics, input(1, "defective", List.of())))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("return_not_delivered"));
        order.setStatus(DistributorOrderStatus.DELIVERED);
        order.setDeliveredAt(Instant.now().minus(Duration.ofDays(20)));
        assertThatThrownBy(() -> service.create(logistics, input(1, "damaged_in_transit", List.of())))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("return_window_closed"));
        // A defect is still within its (longer) period.
        assertThat(service.create(logistics, input(1, "defective", List.of())).status()).isEqualTo("requested");
        order.setDeliveredAt(Instant.now().minus(Duration.ofDays(400)));
        assertThatThrownBy(() -> service.create(logistics, input(1, "defective", List.of())))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("return_warranty_inactive"));
    }

    @Test
    void unitsAndSerialsAlreadyInAReturnCannotBeReturnedAgain() {
        DistributorReturn earlier = new DistributorReturn();
        earlier.setOrderLineId(line.getId());
        earlier.setQuantity(9);
        earlier.setStatus(DistributorReturn.Status.APPROVED);
        earlier.setSerialsJson("[\"SN-9\"]");
        when(returns.findByOrderId(order.getId())).thenReturn(List.of(earlier));
        assertThatThrownBy(() -> service.create(logistics, input(2, "wrong_item", List.of())))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("return_already_returned"));
        assertThatThrownBy(() -> service.create(logistics, input(1, "wrong_item", List.of("SN-9"))))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("return_already_returned"));
        earlier.setStatus(DistributorReturn.Status.REJECTED);
        assertThat(service.create(logistics, input(2, "wrong_item", List.of("SN-9"))).quantity()).as("a rejected return frees them").isEqualTo(2);
    }

    @Test
    void moreSerialsThanUnitsIsRefused() {
        assertThatThrownBy(() -> service.create(logistics, input(1, "wrong_item", List.of("A-1", "A-2"))))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getDetails()).containsEntry("field", "serials"));
    }

    private DistributorReturn received() {
        DistributorReturn rma = new DistributorReturn();
        rma.setId(UUID.randomUUID());
        rma.setNumber("RMA-261129-0001");
        rma.setCompanyId(companyId);
        rma.setOrderId(order.getId());
        rma.setOrderLineId(line.getId());
        rma.setQuantity(2);
        rma.setUnitPrice(new BigDecimal("900.00"));
        rma.setSerialsJson("[]");
        rma.setReason(DistributorReturn.Reason.DEFECTIVE);
        rma.setResolution(DistributorReturn.Resolution.CREDIT_NOTE);
        rma.setStatus(DistributorReturn.Status.RECEIVED);
        when(returns.findByNumber("RMA-261129-0001")).thenReturn(Optional.of(rma));
        return rma;
    }

    @Test
    void settlingIssuesACreditNoteAndPaysTheReturnsOwnInvoiceFirst() {
        DistributorReturn rma = received();
        DistributorCreditNote note = new DistributorCreditNote();
        note.setId(UUID.randomUUID());
        note.setNumber("CN-261129-0002");
        note.setAmount(new BigDecimal("1800.00"));
        when(creditNotes.issue(any())).thenReturn(note);
        DistributorInvoice own = new DistributorInvoice();
        when(invoices.findByOrderId(order.getId())).thenReturn(Optional.of(own));
        when(invoices.findByCompanyIdAndStatus(companyId, DistributorInvoice.Status.OPEN)).thenReturn(List.of());

        var settled = service.settle("RMA-261129-0001", new SettleInput("credited", null, null, null), UUID.randomUUID());

        ArgumentCaptor<DistributorCreditNoteService.Issue> issue = ArgumentCaptor.forClass(DistributorCreditNoteService.Issue.class);
        verify(creditNotes).issue(issue.capture());
        assertThat(issue.getValue().amount()).isEqualByComparingTo("1800.00");
        assertThat(issue.getValue().source()).isEqualTo(DistributorCreditNote.Source.RETURN);
        assertThat(issue.getValue().sourceRef()).isEqualTo("RMA-261129-0001");
        var applies = inOrder(creditNotes);
        applies.verify(creditNotes).apply(eq(note), eq(List.of(own)), any());
        applies.verify(creditNotes).apply(eq(note), eq(List.of()), any());
        assertThat(settled.rma().status()).isEqualTo("resolved");
        assertThat(rma.getOutcome()).isEqualTo(DistributorReturn.Outcome.CREDITED);
        assertThat(rma.getCreditNoteId()).isEqualTo(note.getId());
    }

    @Test
    void creditCanBeKeptAndNeverExceedsWhatTheUnitsCost() {
        DistributorReturn rma = received();
        assertThatThrownBy(() -> service.settle("RMA-261129-0001", new SettleInput("credited", new BigDecimal("1800.01"), null, null), null))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("invalid_amount"));
        DistributorCreditNote note = new DistributorCreditNote();
        note.setId(UUID.randomUUID());
        note.setAmount(new BigDecimal("500.00"));
        when(creditNotes.issue(any())).thenReturn(note);
        service.settle("RMA-261129-0001", new SettleInput("credited", new BigDecimal("500"), "keep_as_credit", null), null);
        verify(creditNotes, never()).apply(any(), any(), any());
        assertThat(rma.getStatus()).isEqualTo(DistributorReturn.Status.RESOLVED);
    }

    @Test
    void theStepsGoInOrder() {
        DistributorReturn rma = received();
        rma.setStatus(DistributorReturn.Status.REQUESTED);
        assertThatThrownBy(() -> service.receive("RMA-261129-0001", null, null))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("invalid_transition"));
        assertThatThrownBy(() -> service.reject("RMA-261129-0001", new DistributorReturnService.RejectInput(" "), null))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("reason_required"));
        service.approve("RMA-261129-0001", null, null);
        assertThat(rma.getStatus()).isEqualTo(DistributorReturn.Status.APPROVED);
        service.receive("RMA-261129-0001", null, null);
        assertThat(rma.getStatus()).isEqualTo(DistributorReturn.Status.RECEIVED);
        service.settle("RMA-261129-0001", new SettleInput("replaced", null, null, "Swapped"), null);
        assertThat(rma.getOutcome()).isEqualTo(DistributorReturn.Outcome.REPLACED);
        verify(creditNotes, never()).issue(any());
    }
}
