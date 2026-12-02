package com.buyology.ecommerce.order.repository;

import com.buyology.ecommerce.b2b.quote.domain.B2bQuote;
import com.buyology.ecommerce.b2b.quote.domain.B2bQuoteStatus;
import com.buyology.ecommerce.b2b.quote.repository.B2bQuoteRepository;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.domain.enums.DeliveryMethod;
import com.buyology.ecommerce.order.domain.enums.OrderPaymentMethod;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The payout query against a real Postgres: delivered is not enough, the money has to have arrived.
 *
 * <p>{@code OrderPaidAuthorityTest} holds the shape of this query in the unit run. Only a database can
 * say that it parses, and which rows it actually returns.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
class SupplierPayoutMoneyReceivedIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired OrderItemRepository items;
    @Autowired OrderRepository orders;
    @Autowired B2bQuoteRepository quotes;
    @Autowired EntityManager em;

    private final UUID supplier = UUID.randomUUID();

    private Order delivered(OrderPaymentMethod method) {
        Order order = new Order();
        order.setUserId(UUID.randomUUID());
        order.setAuthCredentialId(UUID.randomUUID());
        order.setCartId(UUID.randomUUID());
        order.setDeliveryMethod(DeliveryMethod.REGULAR);
        order.setStatus(OrderStatus.DELIVERED);
        order.setPaymentMethod(method);
        order.setCurrency("AED");
        order.setSubtotal(new BigDecimal("100.00"));
        order.setShippingFee(BigDecimal.ZERO);
        order.setDiscount(BigDecimal.ZERO);
        order.setTotalAmount(new BigDecimal("100.00"));

        OrderItem item = new OrderItem();
        item.setOrder(order);
        item.setProductId(UUID.randomUUID());
        item.setProductSku("SKU-" + UUID.randomUUID());
        item.setSupplierId(supplier);
        item.setQuantity(1);
        item.setUnitPrice(new BigDecimal("100.00"));
        item.setTotalPrice(new BigDecimal("100.00"));
        order.getItems().add(item);
        return order;
    }

    private List<OrderItem> eligible() {
        orders.flush();
        em.clear();
        return items.findPayoutEligibleBySupplierId(supplier);
    }

    @Test
    void aDeliveredCardOrderThatWasPaidIsEligible() {
        Order paid = delivered(OrderPaymentMethod.ONLINE);
        paid.setPaidAt(Instant.now());
        orders.save(paid);

        assertEquals(1, eligible().size());
    }

    @Test
    void aDeliveredOrderNobodyPaidForIsNot() {
        orders.save(delivered(OrderPaymentMethod.ONLINE));

        assertTrue(eligible().isEmpty(), "delivered is not the same as paid for");
    }

    @Test
    void aDeliveredCashOrderWaitsForTheCashToBeBooked() {
        Order cash = delivered(OrderPaymentMethod.CASH_ON_DELIVERY);
        cash = orders.save(cash);
        assertTrue(eligible().isEmpty(), "no cash recorded yet");

        Order reloaded = orders.findById(cash.getId()).orElseThrow();
        reloaded.setCodCollectedAt(Instant.now());
        orders.save(reloaded);

        assertEquals(1, eligible().size());
    }

    @Test
    void anOrderFromBeforeThePaymentMethodColumnStillCounts() {
        // Rows that predate cash on delivery hold NULL, which `<> CASH_ON_DELIVERY` alone would drop.
        Order old = delivered(null);
        old.setPaidAt(Instant.now());
        orders.save(old);

        assertEquals(1, eligible().size());
    }

    @Test
    void aB2bBankTransferVerifiedBeforePaidAtWasStampedStaysPayable() {
        Order transfer = orders.save(delivered(OrderPaymentMethod.ONLINE));
        B2bQuote quote = new B2bQuote();
        quote.setOrderId(transfer.getId());
        quote.setPaymentVerifiedAt(Instant.now());
        quote.setCredentialId(UUID.randomUUID());
        quote.setCountryCode("UAE");
        quote.setCurrency("AED");
        quote.setStatus(B2bQuoteStatus.ORDERED);
        quotes.save(quote);

        assertEquals(1, eligible().size());
    }
}
