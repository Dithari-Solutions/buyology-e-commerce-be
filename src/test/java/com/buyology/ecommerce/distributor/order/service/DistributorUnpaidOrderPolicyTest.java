package com.buyology.ecommerce.distributor.order.service;

import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.config.DistributorPolicyProperties;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferAllocationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Unpaid bank-transfer orders: one reminder, then cancelled, unless anything was paid or a proof waits for review. */
class DistributorUnpaidOrderPolicyTest {

    private final DistributorOrderRepository orders = mock(DistributorOrderRepository.class);
    private final DistributorInvoiceRepository invoices = mock(DistributorInvoiceRepository.class);
    private final DistributorBankTransferAllocationRepository transfers = mock(DistributorBankTransferAllocationRepository.class);
    private final DistributorOrderService orderService = mock(DistributorOrderService.class);
    private final DistributorPolicyProperties policy = new DistributorPolicyProperties();
    private final DistributorCommerceMailer mailer = mock(DistributorCommerceMailer.class);
    private final DistributorUnpaidOrderPolicy job = new DistributorUnpaidOrderPolicy(orders, invoices, transfers, orderService,
            policy, mock(DistributorNotifier.class), mailer, mock(PlatformTransactionManager.class));

    private final DistributorOrder order = new DistributorOrder();
    private final DistributorInvoice invoice = new DistributorInvoice();

    @BeforeEach
    void setUp() {
        order.setId(UUID.randomUUID());
        order.setNumber("DO-261110-0001");
        order.setCompanyId(UUID.randomUUID());
        order.setStatus(DistributorOrderStatus.AWAITING_PAYMENT);
        order.setPaymentMethod(DistributorPaymentMethod.BANK_TRANSFER);
        order.setTotal(new BigDecimal("1000.00"));
        order.setCurrency("USD");
        invoice.setId(UUID.randomUUID());
        invoice.setNumber("INV-261110-0002");
        invoice.setTotal(new BigDecimal("1000.00"));
        invoice.setAmountPaid(BigDecimal.ZERO);
        invoice.setStatus(DistributorInvoice.Status.OPEN);
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));
        when(invoices.findByOrderId(order.getId())).thenReturn(Optional.of(invoice));
        when(transfers.invoicesInOpenTransfers(anyCollection(), anyCollection())).thenReturn(List.of());
        when(orders.findByPaymentMethodAndStatusAndCreatedAtBefore(eq(DistributorPaymentMethod.BANK_TRANSFER),
                eq(DistributorOrderStatus.AWAITING_PAYMENT), any())).thenAnswer(call ->
                order.getCreatedAt().isBefore(call.getArgument(2)) ? List.of(order) : List.of());
    }

    private void placedDaysAgo(int days) throws Exception {
        java.lang.reflect.Field created = DistributorOrder.class.getDeclaredField("createdAt");
        created.setAccessible(true);
        created.set(order, Instant.now().minus(Duration.ofDays(days)).minusSeconds(60));
    }

    @Test
    void aFifteenDayOldUnpaidOrderIsCancelled() throws Exception {
        placedDaysAgo(15);
        job.sweep();
        verify(orderService).cancel(eq(order), eq(null), anyString());
    }

    @Test
    void elevenDaysInItIsRemindedOnceAndNotCancelled() throws Exception {
        placedDaysAgo(11);
        job.sweep();
        assertThat(order.getUnpaidReminderSentAt()).isNotNull();
        verify(mailer).paymentReminder(any(), eq("DO-261110-0001"), eq("INV-261110-0002"), any(), eq("USD"), any());
        verify(orderService, never()).cancel(any(), any(), anyString());
        job.sweep();
        verify(mailer, org.mockito.Mockito.times(1)).paymentReminder(any(), any(), any(), any(), any(), any());
    }

    @Test
    void anythingPaidOrAProofUnderReviewKeepsTheOrder() throws Exception {
        placedDaysAgo(30);
        invoice.setAmountPaid(new BigDecimal("10.00"));
        job.sweep();
        invoice.setAmountPaid(BigDecimal.ZERO);
        when(transfers.invoicesInOpenTransfers(anyCollection(), anyCollection())).thenReturn(List.of(invoice.getId()));
        job.sweep();
        verify(orderService, never()).cancel(any(), any(), anyString());
    }

    @Test
    void zeroDaysSwitchesThePolicyOff() throws Exception {
        placedDaysAgo(300);
        policy.setUnpaidCancelDays(0);
        job.sweep();
        verify(orderService, never()).cancel(any(), any(), anyString());
        verify(orders, never()).findByPaymentMethodAndStatusAndCreatedAtBefore(any(), any(), any());
    }
}
