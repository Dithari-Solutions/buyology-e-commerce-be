package com.buyology.ecommerce.distributor.store;

import com.buyology.ecommerce.distributor.access.DistributorAction;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver;
import com.buyology.ecommerce.distributor.store.DistributorStoreOrderService.StatusInput;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.domain.enums.DeliveryMethod;
import com.buyology.ecommerce.order.domain.enums.OrderPaymentMethod;
import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.order.service.OrderService;
import com.buyology.ecommerce.product.repository.ProductMediaRepository;
import com.buyology.ecommerce.product.repository.ProductTranslationRepository;
import com.buyology.ecommerce.store.domain.Store;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Store orders: what a distributor sees and may move, with the storefront's own rules doing the moving. */
class DistributorStoreOrderServiceTest {

    private final CompanyContextResolver contexts = mock(CompanyContextResolver.class);
    private final OrderRepository orders = mock(OrderRepository.class);
    private final OrderService orderService = mock(OrderService.class);
    private final DistributorStoreOrderService service = new DistributorStoreOrderService(contexts,
            mock(DistributorRetailOrderRepository.class), orders, orderService, mock(ProductTranslationRepository.class),
            mock(ProductMediaRepository.class), mock(DistributorAudit.class));

    private final UUID companyId = UUID.randomUUID();
    private final Store store = new Store();
    private final Order order = new Order();
    private final DistributorPrincipal logistics = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), companyId,
            DistributorMember.Role.LOGISTICS, "Khalid", null);

    @BeforeEach
    void setUp() {
        store.setId(UUID.randomUUID());
        DistributorCompany company = new DistributorCompany();
        company.setId(companyId);
        when(contexts.of(companyId)).thenReturn(new CompanyContextResolver.CompanyContext(company, null, store));
        order.setId(UUID.randomUUID());
        order.setStatus(OrderStatus.PAID);
        order.setPaymentMethod(OrderPaymentMethod.ONLINE);
        order.setDeliveryMethod(DeliveryMethod.REGULAR);
        order.setTotalAmount(new BigDecimal("2500.00"));
        order.setCurrency("INR");
        order.getItems().add(item(store.getId()));
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));
        when(orderService.allowsTransition(eq(order), any())).thenAnswer(call ->
                call.getArgument(1) == OrderStatus.PACKAGING && order.getStatus() == OrderStatus.PAID);
    }

    private static OrderItem item(UUID storeId) {
        OrderItem item = new OrderItem();
        item.setProductId(UUID.randomUUID());
        item.setStoreId(storeId);
        item.setProductSku("LAPTOP-1");
        item.setQuantity(1);
        item.setUnitPrice(new BigDecimal("2500.00"));
        item.setTotalPrice(new BigDecimal("2500.00"));
        return item;
    }

    @Test
    void ownersAndLogisticsFulfilEveryoneSees() {
        assertThat(DistributorAction.STORE_ORDERS_FULFIL.allows(DistributorMember.Role.LOGISTICS)).isTrue();
        assertThat(DistributorAction.STORE_ORDERS_FULFIL.allows(DistributorMember.Role.OWNER)).isTrue();
        assertThat(DistributorAction.STORE_ORDERS_FULFIL.allows(DistributorMember.Role.BUYER)).isFalse();
        assertThat(DistributorAction.STORE_ORDERS_FULFIL.allows(DistributorMember.Role.FINANCE)).isFalse();
        assertThat(DistributorAction.STORE_ORDERS_VIEW.allows(DistributorMember.Role.FINANCE)).isTrue();
    }

    @Test
    void theViewCarriesOnlyWhatFulfilmentNeeds() {
        order.setRecipientFirstName("Priya");
        order.setRecipientLastName("Sharma");
        order.setRecipientPhone("+919812345678");
        order.setCity("Mumbai");
        var view = service.get(logistics, order.getId());
        assertThat(view.number()).isEqualTo("#" + order.getId().toString().substring(0, 8).toUpperCase());
        assertThat(view.customer().name()).isEqualTo("Priya Sharma");
        assertThat(view.deliveryAddress().city()).isEqualTo("Mumbai");
        assertThat(view.allowedNext()).containsExactly("packaging");
        assertThat(view.fulfilledByYou()).isTrue();
    }

    @Test
    void anUnpaidOnlineOrderOrAnotherStoresOrderIsNotFound() {
        order.setStatus(OrderStatus.PENDING_PAYMENT);
        assertThatThrownBy(() -> service.get(logistics, order.getId()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("not_found"));
        order.setStatus(OrderStatus.PAID);
        order.getItems().clear();
        order.getItems().add(item(UUID.randomUUID()));
        assertThatThrownBy(() -> service.get(logistics, order.getId()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("not_found"));
    }

    @Test
    void movingGoesThroughTheStorefrontsRules() {
        service.move(logistics, order.getId(), new StatusInput("packaging", null, null, "Packed"));
        verify(orderService).storeFulfilmentUpdate(order.getId(), store.getId(), logistics.userId(), OrderStatus.PACKAGING,
                null, null, "Packed");
    }

    @Test
    void refundsCancellationsAndJumpsAreRefused() {
        assertThatThrownBy(() -> service.move(logistics, order.getId(), new StatusInput("cancelled", null, null, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("status_not_allowed"));
        assertThatThrownBy(() -> service.move(logistics, order.getId(), new StatusInput("delivered", null, null, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("invalid_transition");
                    assertThat(e.getDetails()).containsEntry("from", "paid").containsEntry("to", "delivered");
                });
        verify(orderService, never()).storeFulfilmentUpdate(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void handingToACourierNeedsTheCarrierAndTracking() {
        order.setStatus(OrderStatus.PACKAGING);
        assertThatThrownBy(() -> service.move(logistics, order.getId(), new StatusInput("in_courier", "Delhivery", null, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("carrier_required"));
    }

    @Test
    void anOrderWithAnotherStoresLinesIsDithariToMove() {
        order.getItems().add(item(UUID.randomUUID()));
        assertThatThrownBy(() -> service.move(logistics, order.getId(), new StatusInput("packaging", null, null, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("mixed_order"));
        assertThat(service.get(logistics, order.getId()).allowedNext()).isEmpty();
    }
}
