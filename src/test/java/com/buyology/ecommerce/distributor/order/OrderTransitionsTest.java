package com.buyology.ecommerce.distributor.order;

import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.service.OrderTransitions;
import org.junit.jupiter.api.Test;

import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.AWAITING_PAYMENT;
import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.CANCELLED;
import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.DELIVERED;
import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.PLACED;
import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.PROCESSING;
import static com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus.SHIPPED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** awaiting_payment → placed → processing → shipped → delivered, cancelled before shipping only. */
class OrderTransitionsTest {

    @Test
    void theHappyPathIsAllowed() {
        assertThat(OrderTransitions.allowed(AWAITING_PAYMENT, PLACED)).isTrue();
        assertThat(OrderTransitions.allowed(PLACED, PROCESSING)).isTrue();
        assertThat(OrderTransitions.allowed(PROCESSING, SHIPPED)).isTrue();
        assertThat(OrderTransitions.allowed(SHIPPED, DELIVERED)).isTrue();
    }

    @Test
    void stepsCannotBeSkipped() {
        assertThat(OrderTransitions.allowed(PLACED, SHIPPED)).isFalse();
        assertThat(OrderTransitions.allowed(PLACED, DELIVERED)).isFalse();
        assertThat(OrderTransitions.allowed(PROCESSING, DELIVERED)).isFalse();
    }

    @Test
    void cancellingStopsAtShipping() {
        assertThat(OrderTransitions.allowed(AWAITING_PAYMENT, CANCELLED)).isTrue();
        assertThat(OrderTransitions.allowed(PLACED, CANCELLED)).isTrue();
        assertThat(OrderTransitions.allowed(PROCESSING, CANCELLED)).isTrue();
        assertThat(OrderTransitions.allowed(SHIPPED, CANCELLED)).isFalse();
    }

    @Test
    void finalStatusesGoNowhere() {
        for (DistributorOrderStatus to : DistributorOrderStatus.values()) {
            assertThat(OrderTransitions.allowed(DELIVERED, to)).isFalse();
            assertThat(OrderTransitions.allowed(CANCELLED, to)).isFalse();
        }
    }

    @Test
    void anAdminCannotReleaseAnUnpaidOrderByHand() {
        assertThatThrownBy(() -> OrderTransitions.requireManual(AWAITING_PAYMENT, PROCESSING))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("awaiting_payment"));
        assertThatThrownBy(() -> OrderTransitions.requireManual(DELIVERED, CANCELLED))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("final_status"));
        assertThatThrownBy(() -> OrderTransitions.requireManual(PLACED, DELIVERED))
                .isInstanceOfSatisfying(DistributorException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("invalid_transition");
                    assertThat(e.getDetails()).containsEntry("from", "placed").containsEntry("to", "delivered");
                });
        OrderTransitions.requireManual(AWAITING_PAYMENT, CANCELLED);
    }
}
