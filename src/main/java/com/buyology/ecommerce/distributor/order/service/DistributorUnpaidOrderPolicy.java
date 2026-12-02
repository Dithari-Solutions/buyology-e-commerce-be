package com.buyology.ecommerce.distributor.order.service;

import com.buyology.ecommerce.common.utils.BusinessZone;
import com.buyology.ecommerce.distributor.billing.DistributorInvoice;
import com.buyology.ecommerce.distributor.billing.DistributorInvoiceRepository;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.config.DistributorPolicyProperties;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransfer;
import com.buyology.ecommerce.distributor.payment.repository.DistributorBankTransferAllocationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The owner's policy for bank-transfer orders nobody pays: a reminder {@code unpaidReminderDaysBefore} days
 * before, then automatic cancellation {@code DISTRIBUTOR_UNPAID_CANCEL_DAYS} days after the order was placed
 * (14 by default; 0 switches both off). The cancellation is the ordinary one: the invoice is voided, the stock
 * and any allocation units come back, and the team is told.
 *
 * <p>An order is left alone while anything was paid on it or a transfer proof for it waits for Dithari's review:
 * cancelling under a payment that is on its way would be worse than waiting. Each order is handled in its own
 * transaction and re-checked there, so running on both servers at once is harmless.
 */
@Component
public class DistributorUnpaidOrderPolicy {

    private static final Logger log = LoggerFactory.getLogger(DistributorUnpaidOrderPolicy.class);
    private static final Set<DistributorBankTransfer.Status> OPEN_TRANSFERS =
            Set.of(DistributorBankTransfer.Status.SUBMITTED, DistributorBankTransfer.Status.UNDER_REVIEW);

    private final DistributorOrderRepository orders;
    private final DistributorInvoiceRepository invoices;
    private final DistributorBankTransferAllocationRepository transferAllocations;
    private final DistributorOrderService orderService;
    private final DistributorPolicyProperties policy;
    private final DistributorNotifier notifier;
    private final DistributorCommerceMailer mailer;
    private final TransactionTemplate tx;

    public DistributorUnpaidOrderPolicy(DistributorOrderRepository orders, DistributorInvoiceRepository invoices,
                                        DistributorBankTransferAllocationRepository transferAllocations,
                                        DistributorOrderService orderService, DistributorPolicyProperties policy,
                                        DistributorNotifier notifier, DistributorCommerceMailer mailer,
                                        PlatformTransactionManager transactionManager) {
        this.orders = orders;
        this.invoices = invoices;
        this.transferAllocations = transferAllocations;
        this.orderService = orderService;
        this.policy = policy;
        this.notifier = notifier;
        this.mailer = mailer;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${distributor.unpaid-order-sweep-interval-ms:3600000}", initialDelay = 900_000)
    public void sweep() {
        int days = policy.getUnpaidCancelDays();
        if (days <= 0) return;
        Instant now = Instant.now();
        remind(now, days);
        cancel(now, days);
    }

    /** Orders placed more than (days − reminder) days ago and not reminded yet get one reminder. */
    void remind(Instant now, int days) {
        int before = Math.min(policy.getUnpaidReminderDaysBefore(), days - 1);
        if (before <= 0) return;
        Instant cutoff = now.minus(Duration.ofDays(days - before));
        for (UUID id : candidates(cutoff)) {
            try {
                tx.executeWithoutResult(status -> orders.findById(id).ifPresent(order -> {
                    if (order.getUnpaidReminderSentAt() != null || !unpaidAndQuiet(order)) return;
                    Instant cancelAt = order.getCreatedAt().plus(Duration.ofDays(days));
                    String cancelOn = cancelAt.atZone(BusinessZone.ID).toLocalDate().toString();
                    DistributorInvoice invoice = invoices.findByOrderId(order.getId()).orElse(null);
                    order.setUnpaidReminderSentAt(now);
                    orders.save(order);
                    Set<String> to = notifier.fanOut(order.getCompanyId(), DistributorNotifier.ORDER_PAYMENT_REMINDER,
                            DistributorNotifier.params("orderId", order.getNumber(),
                                    "invoiceId", invoice == null ? null : invoice.getNumber(), "cancelOn", cancelOn),
                            "/orders/" + order.getNumber(),
                            notifier.team(order.getCompanyId(), order.getPlacedByMemberId(), DistributorMember.Role.OWNER,
                                    DistributorMember.Role.FINANCE));
                    mailer.paymentReminder(to, order.getNumber(), invoice == null ? null : invoice.getNumber(),
                            invoice == null ? order.getTotal() : invoice.balance(), order.getCurrency(), cancelOn);
                }));
            } catch (RuntimeException e) {
                log.warn("[DISTRIBUTOR] could not remind about unpaid order {}: {}", id, e.toString());
            }
        }
    }

    void cancel(Instant now, int days) {
        Instant cutoff = now.minus(Duration.ofDays(days));
        for (UUID id : candidates(cutoff)) {
            try {
                tx.executeWithoutResult(status -> orders.findById(id).ifPresent(order -> {
                    if (!unpaidAndQuiet(order) || !order.getCreatedAt().isBefore(cutoff)) return;
                    orderService.cancel(order, null, "Not paid within " + days + " days of ordering");
                }));
            } catch (RuntimeException e) {
                log.warn("[DISTRIBUTOR] could not cancel unpaid order {}: {}", id, e.toString());
            }
        }
    }

    private List<UUID> candidates(Instant placedBefore) {
        List<UUID> ids = tx.execute(status -> orders.findByPaymentMethodAndStatusAndCreatedAtBefore(
                        DistributorPaymentMethod.BANK_TRANSFER, DistributorOrderStatus.AWAITING_PAYMENT, placedBefore).stream()
                .map(DistributorOrder::getId).toList());
        return ids == null ? List.of() : ids;
    }

    /** Still waiting, nothing paid on it, and no transfer proof for it waiting to be reviewed. */
    boolean unpaidAndQuiet(DistributorOrder order) {
        if (order.getStatus() != DistributorOrderStatus.AWAITING_PAYMENT
                || order.getPaymentMethod() != DistributorPaymentMethod.BANK_TRANSFER) {
            return false;
        }
        DistributorInvoice invoice = invoices.findByOrderId(order.getId()).orElse(null);
        if (invoice == null) return true;
        if (Money.positive(invoice.getAmountPaid())) return false;
        return transferAllocations.invoicesInOpenTransfers(List.of(invoice.getId()), OPEN_TRANSFERS).isEmpty();
    }
}
