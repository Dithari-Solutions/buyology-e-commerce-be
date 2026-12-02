package com.buyology.ecommerce.order.service;

import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A customer cannot self-cancel, and be refunded at once, after the goods may have left when no courier
 * partner can confirm the stop (FIX-16).
 */
class CustomerCancelHandoverTest {

    @Test
    @SuppressWarnings("deprecation")
    void handedOverOrdersWithoutAQuiqupJobGoThroughSupport() {
        for (OrderStatus status : new OrderStatus[]{OrderStatus.READY_FOR_PICKUP, OrderStatus.IN_COURIER,
                OrderStatus.COURIER_ASSIGNED, OrderStatus.PICKED_UP}) {
            assertTrue(OrderService.needsCourierConfirmation(status, false), status.name());
        }
    }

    @Test
    void aQuiqupJobIsItsOwnConfirmation() {
        assertFalse(OrderService.needsCourierConfirmation(OrderStatus.IN_COURIER, true));
        assertFalse(OrderService.needsCourierConfirmation(OrderStatus.READY_FOR_PICKUP, true));
    }

    @Test
    void ordersStillInTheWarehouseCanBeCancelledAsBefore() {
        for (OrderStatus status : new OrderStatus[]{OrderStatus.PENDING_PAYMENT, OrderStatus.PAID, OrderStatus.PACKAGING}) {
            assertFalse(OrderService.needsCourierConfirmation(status, false), status.name());
        }
    }
}
