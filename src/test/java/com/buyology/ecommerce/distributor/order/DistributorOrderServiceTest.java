package com.buyology.ecommerce.distributor.order;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DistributorMailer;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.DeliverInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.ShipInput;
import com.buyology.ecommerce.distributor.order.domain.DeliveryOption;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderEvent;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import com.buyology.ecommerce.distributor.order.domain.DistributorShipment;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderEventRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorShipmentRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorErpSyncService;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderCancelledEvent;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderService;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderViews;
import com.buyology.ecommerce.distributor.store.DistributorStockPushService;
import com.buyology.ecommerce.store.repository.CountryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Dithari moving an order: processing, shipping, delivery with the stock push, payment release, cancel. */
class DistributorOrderServiceTest {

    private final DistributorOrderRepository orders = mock(DistributorOrderRepository.class);
    private final DistributorOrderEventRepository events = mock(DistributorOrderEventRepository.class);
    private final DistributorShipmentRepository shipments = mock(DistributorShipmentRepository.class);
    private final DistributorInvoiceRepository invoices = mock(DistributorInvoiceRepository.class);
    private final DistributorInvoiceService invoiceService = mock(DistributorInvoiceService.class);
    private final DistributorStockPushService stockPush = mock(DistributorStockPushService.class);
    private final DistributorErpSyncService erpSync = mock(DistributorErpSyncService.class);
    private final DistributorMailer mailer = mock(DistributorMailer.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final DistributorOrderViews views = mock(DistributorOrderViews.class);
    private final DistributorOrderService service = new DistributorOrderService(orders, events, shipments, invoices,
            invoiceService, mock(DistributorCompanyRepository.class), mock(CountryRepository.class), views, stockPush, erpSync,
            mailer, mock(DistributorAudit.class), new DistributorProperties(), publisher, mock(PlatformTransactionManager.class),
            mock(com.buyology.ecommerce.distributor.notification.DistributorNotifier.class));

    private final DistributorOrder order = new DistributorOrder();
    private final UUID admin = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        order.setId(UUID.randomUUID());
        order.setNumber("DO-261129-0007");
        order.setCompanyId(UUID.randomUUID());
        order.setPlacedByMemberId(UUID.randomUUID());
        order.setDeliveryOption(DeliveryOption.STANDARD);
        order.setPaymentMethod(DistributorPaymentMethod.ACCOUNT);
        order.setTotal(new BigDecimal("100.00"));
        when(orders.findByNumber(order.getNumber())).thenReturn(Optional.of(order));
        // One view per order, as the real builder returns.
        when(views.views(any())).thenAnswer(call -> ((List<?>) call.getArgument(0)).stream()
                .map(o -> (com.buyology.ecommerce.distributor.order.OrderDtos.OrderView) null).toList());
    }

    @Test
    void placedThenProcessing() {
        order.setStatus(DistributorOrderStatus.PLACED);
        service.markProcessing(order.getNumber(), admin);
        assertThat(order.getStatus()).isEqualTo(DistributorOrderStatus.PROCESSING);
        assertThat(order.getProcessingAt()).isNotNull();
        ArgumentCaptor<DistributorOrderEvent> event = ArgumentCaptor.forClass(DistributorOrderEvent.class);
        verify(events).save(event.capture());
        assertThat(event.getValue().getStatus()).isEqualTo(DistributorOrderStatus.PROCESSING);
        assertThat(event.getValue().getActorId()).isEqualTo(admin);
    }

    @Test
    void anUnpaidOrderCannotBeProcessed() {
        order.setStatus(DistributorOrderStatus.AWAITING_PAYMENT);
        assertThatThrownBy(() -> service.markProcessing(order.getNumber(), admin))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("awaiting_payment"));
    }

    @Test
    void shippingRecordsCarrierTrackingAndParcels() {
        order.setStatus(DistributorOrderStatus.PROCESSING);
        service.ship(order.getNumber(), new ShipInput("DHL", "JD0001", 3, new BigDecimal("42.5"), null, null), admin);
        ArgumentCaptor<DistributorShipment> shipment = ArgumentCaptor.forClass(DistributorShipment.class);
        verify(shipments).save(shipment.capture());
        assertThat(shipment.getValue().getCarrier()).isEqualTo("DHL");
        assertThat(shipment.getValue().getParcelCount()).isEqualTo(3);
        assertThat(shipment.getValue().getMode()).isEqualTo(DistributorShipment.Mode.PARCEL);
        assertThat(order.getStatus()).isEqualTo(DistributorOrderStatus.SHIPPED);
        verify(mailer).orderShipped(any(), any(), any(), any());
    }

    @Test
    void shippingNeedsACarrierAndProcessing() {
        order.setStatus(DistributorOrderStatus.PROCESSING);
        assertThatThrownBy(() -> service.ship(order.getNumber(), new ShipInput(" ", "X1", 1, null, null, null), admin))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getDetails()).containsEntry("field", "carrier"));
        order.setStatus(DistributorOrderStatus.PLACED);
        assertThatThrownBy(() -> service.ship(order.getNumber(), new ShipInput("DHL", "X1", 1, null, null, null), admin))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("invalid_transition"));
    }

    @Test
    void deliveryPushesTheStockBeforeTheOrderIsSaved() {
        order.setStatus(DistributorOrderStatus.SHIPPED);
        DistributorShipment shipment = new DistributorShipment();
        when(shipments.findByOrderIdOrderByShippedAtAsc(order.getId())).thenReturn(List.of(shipment));

        service.deliver(order.getNumber(), new DeliverInput("Ravi K.", "POD-1"), admin);

        assertThat(order.getStatus()).isEqualTo(DistributorOrderStatus.DELIVERED);
        assertThat(order.getDeliveredAt()).isNotNull();
        assertThat(shipment.getReceivedBy()).isEqualTo("Ravi K.");
        InOrder sequence = inOrder(stockPush, orders);
        sequence.verify(stockPush).push(order);
        sequence.verify(orders).save(order);
        verify(mailer).orderDelivered(any(), any());
    }

    @Test
    void aFailedStockPushFailsTheDelivery() {
        order.setStatus(DistributorOrderStatus.SHIPPED);
        when(shipments.findByOrderIdOrderByShippedAtAsc(order.getId())).thenReturn(List.of());
        doThrow(DistributorException.conflict("store_not_configured", "no store")).when(stockPush).push(order);
        assertThatThrownBy(() -> service.deliver(order.getNumber(), null, admin))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("store_not_configured"));
        verify(orders, never()).save(order);
        verify(mailer, never()).orderDelivered(any(), any());
    }

    @Test
    void onlyAShippedOrderCanBeDelivered() {
        order.setStatus(DistributorOrderStatus.PROCESSING);
        assertThatThrownBy(() -> service.deliver(order.getNumber(), null, admin))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("invalid_transition"));
        verify(stockPush, never()).push(any());
    }

    @Test
    void aPaidInvoiceReleasesItsAwaitingOrderOnce() {
        order.setStatus(DistributorOrderStatus.AWAITING_PAYMENT);
        DistributorInvoice invoice = new DistributorInvoice();
        invoice.setOrderId(order.getId());
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));

        service.releaseAfterPayment(List.of(invoice), "pi_123");
        assertThat(order.getStatus()).isEqualTo(DistributorOrderStatus.PLACED);
        assertThat(order.getPlacedAt()).isNotNull();
        verify(erpSync).syncAfterCommit(order.getId());

        // A second delivery of the same payment changes nothing.
        service.releaseAfterPayment(List.of(invoice), "pi_123");
        verify(events, org.mockito.Mockito.times(1)).save(any());
    }

    @Test
    void adminCancelVoidsTheInvoiceAndTellsStripe() {
        order.setStatus(DistributorOrderStatus.PROCESSING);
        service.cancelByAdmin(order.getNumber(), "Customer asked", admin);
        assertThat(order.getStatus()).isEqualTo(DistributorOrderStatus.CANCELLED);
        assertThat(order.getCancelReason()).isEqualTo("Customer asked");
        verify(invoiceService).voidFor(any(), any());
        ArgumentCaptor<Object> published = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(published.capture());
        assertThat(published.getValue()).isInstanceOf(DistributorOrderCancelledEvent.class);
    }

    @Test
    void aShippedOrderCannotBeCancelled() {
        order.setStatus(DistributorOrderStatus.SHIPPED);
        assertThatThrownBy(() -> service.cancelByAdmin(order.getNumber(), "late", admin))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("invalid_transition"));
    }

    @Test
    void aDistributorCancelsOnlyUnpaidOrdersItMayTouch() {
        UUID company = order.getCompanyId();
        when(orders.findByNumberAndCompanyId(order.getNumber(), company)).thenReturn(Optional.of(order));
        order.setStatus(DistributorOrderStatus.AWAITING_PAYMENT);
        DistributorInvoice invoice = new DistributorInvoice();
        invoice.setAmountPaid(new BigDecimal("10.00"));
        when(invoices.findByOrderId(order.getId())).thenReturn(Optional.of(invoice));

        DistributorPrincipal owner = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), company,
                DistributorMember.Role.OWNER, "Owner", null);
        assertThatThrownBy(() -> service.cancelByDistributor(owner, order.getNumber()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("cannot_cancel"));

        DistributorPrincipal otherBuyer = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), company,
                DistributorMember.Role.BUYER, "Buyer", null);
        assertThatThrownBy(() -> service.cancelByDistributor(otherBuyer, order.getNumber()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("forbidden"));

        invoice.setAmountPaid(BigDecimal.ZERO);
        service.cancelByDistributor(owner, order.getNumber());
        assertThat(order.getStatus()).isEqualTo(DistributorOrderStatus.CANCELLED);
    }

    @Test
    void anotherCompanysOrderIsNotFound() {
        when(orders.findByNumberAndCompanyId(any(), any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(UUID.randomUUID(), order.getNumber()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("not_found"));
    }
}
