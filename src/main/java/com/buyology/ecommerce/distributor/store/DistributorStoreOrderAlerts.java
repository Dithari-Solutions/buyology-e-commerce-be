package com.buyology.ecommerce.distributor.store;

import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.event.OrderPaidEvent;
import com.buyology.ecommerce.order.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Tells a distributor's team that a retail order of its region store is there to fulfil: when it is paid, or at
 * once for a cash order (both publish OrderPaidEvent once the order is committed). In-app for the owners and
 * logistics, and by email to those who keep it. A Dithari store has no company linked, so nothing happens there.
 */
@Component
public class DistributorStoreOrderAlerts {

    private static final Logger log = LoggerFactory.getLogger(DistributorStoreOrderAlerts.class);

    private final OrderRepository orders;
    private final DistributorCompanyRepository companies;
    private final DistributorNotifier notifier;
    private final DistributorCommerceMailer mailer;
    private final TransactionTemplate tx;

    public DistributorStoreOrderAlerts(OrderRepository orders, DistributorCompanyRepository companies,
                                       DistributorNotifier notifier, DistributorCommerceMailer mailer,
                                       PlatformTransactionManager transactionManager) {
        this.orders = orders;
        this.companies = companies;
        this.notifier = notifier;
        this.mailer = mailer;
        this.tx = new TransactionTemplate(transactionManager);
        // After the order's own transaction committed: writing the feed needs a transaction of its own.
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderPaid(OrderPaidEvent event) {
        try {
            tx.executeWithoutResult(status -> alert(event.getOrderId()));
        } catch (RuntimeException e) {
            // The order is placed and paid; a missed alert must never surface as an error to the shopper.
            log.warn("[DISTRIBUTOR] could not alert the store about order {}: {}", event.getOrderId(), e.toString());
        }
    }

    void alert(UUID orderId) {
        Order order = orders.findById(orderId).orElse(null);
        if (order == null || order.getItems() == null || order.getItems().isEmpty()) return;
        Set<UUID> storeIds = order.getItems().stream().map(OrderItem::getStoreId).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        if (storeIds.isEmpty()) return;
        for (DistributorCompany company : companies.findByStoreIdIn(storeIds)) {
            if (!company.isActive()) continue;
            int units = order.getItems().stream().filter(i -> company.getStoreId().equals(i.getStoreId()))
                    .mapToInt(i -> i.getQuantity() == null ? 0 : i.getQuantity()).sum();
            String number = DistributorStoreOrderService.number(order.getId());
            Set<String> to = notifier.fanOut(company.getId(), DistributorNotifier.STORE_ORDER_RECEIVED,
                    DistributorNotifier.params("orderId", order.getId().toString(), "number", number, "units", units),
                    "/my-store/orders/" + order.getId(),
                    notifier.team(company.getId(), (UUID) null, DistributorMember.Role.OWNER, DistributorMember.Role.LOGISTICS));
            mailer.storeOrderReceived(to, number, units, order.isCashOnDelivery());
        }
    }
}
