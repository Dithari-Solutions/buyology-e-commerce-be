package com.buyology.ecommerce.distributor.order.service;

import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.AWAITING_PAYMENT;
import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.CANCELLED;
import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.DELIVERED;
import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.PLACED;
import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.PROCESSING;
import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.SHIPPED;

/**
 * The order state machine: awaiting_payment → placed → processing → shipped → delivered, cancelled from
 * any status before shipping. awaiting_payment → placed belongs to the payment (webhook or transfer
 * approval), never to a person moving the order by hand.
 */
public final class OrderTransitions {

    private static final Map<DistributorOrderStatus, Set<DistributorOrderStatus>> NEXT = new EnumMap<>(DistributorOrderStatus.class);

    static {
        NEXT.put(AWAITING_PAYMENT, EnumSet.of(PLACED, CANCELLED));
        NEXT.put(PLACED, EnumSet.of(PROCESSING, CANCELLED));
        NEXT.put(PROCESSING, EnumSet.of(SHIPPED, CANCELLED));
        NEXT.put(SHIPPED, EnumSet.of(DELIVERED));
        NEXT.put(DELIVERED, EnumSet.noneOf(DistributorOrderStatus.class));
        NEXT.put(CANCELLED, EnumSet.noneOf(DistributorOrderStatus.class));
    }

    private OrderTransitions() {
    }

    public static boolean allowed(DistributorOrderStatus from, DistributorOrderStatus to) {
        return NEXT.getOrDefault(from, Set.of()).contains(to);
    }

    /** For an admin moving the order: refuses with the dashboard's codes. */
    public static void requireManual(DistributorOrderStatus from, DistributorOrderStatus to) {
        if (from.isFinal()) {
            throw DistributorException.conflict("final_status", "The order is already " + from.api())
                    .with("from", from.api()).with("to", to.api());
        }
        if (from == AWAITING_PAYMENT && to != CANCELLED) {
            throw DistributorException.conflict("awaiting_payment", "The order is still waiting for its payment")
                    .with("from", from.api()).with("to", to.api());
        }
        if (!allowed(from, to)) {
            throw DistributorException.conflict("invalid_transition", "An order cannot go from " + from.api() + " to " + to.api())
                    .with("from", from.api()).with("to", to.api());
        }
    }
}
