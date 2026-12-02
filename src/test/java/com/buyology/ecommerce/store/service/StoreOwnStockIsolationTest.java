package com.buyology.ecommerce.store.service;

import com.buyology.ecommerce.erpnext.service.ErpNextClient;
import com.buyology.ecommerce.erpnext.service.ErpOrderSyncService;
import com.buyology.ecommerce.erpnext.service.ErpProductImportService;
import com.buyology.ecommerce.order.domain.Order;
import com.buyology.ecommerce.order.domain.OrderItem;
import com.buyology.ecommerce.order.repository.OrderItemRepository;
import com.buyology.ecommerce.order.repository.OrderRepository;
import com.buyology.ecommerce.product.dto.ProductResponse;
import com.buyology.ecommerce.product.service.ProductService;
import com.buyology.ecommerce.refund.domain.RefundRequest;
import com.buyology.ecommerce.refund.enums.RefundRequestStatus;
import com.buyology.ecommerce.refund.repository.RefundRequestRepository;
import com.buyology.ecommerce.refund.service.RefundRequestService;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.store.repository.StoreProductVariantRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.Column;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * The guarantees per-store stock (V84) rests on, each pinned where it lives: nothing but the stock statements
 * can write a store's own count, ERPNext imports cannot reach it, the ERPNext order push leaves a
 * distributor's own sales out, the storefront shows the store's units, and a return puts them back.
 */
class StoreOwnStockIsolationTest {

    @SuppressWarnings("unchecked")
    private static <T> T build(Class<T> type, Object... overrides) throws Exception {
        Constructor<?> ctor = Arrays.stream(type.getDeclaredConstructors())
                .max((a, b) -> Integer.compare(a.getParameterCount(), b.getParameterCount())).orElseThrow();
        Object[] args = new Object[ctor.getParameterCount()];
        for (int i = 0; i < args.length; i++) {
            Class<?> p = ctor.getParameterTypes()[i];
            Object chosen = null;
            for (Object o : overrides) if (p.isInstance(o)) chosen = o;
            args[i] = chosen != null ? chosen
                    : p == ObjectMapper.class ? new ObjectMapper()
                    : p.isPrimitive() ? java.lang.reflect.Array.get(java.lang.reflect.Array.newInstance(p, 1), 0)
                    : mock(p);
        }
        ctor.setAccessible(true);
        return (T) ctor.newInstance(args);
    }

    @Test
    void anEntitySaveCanNeverWriteTheStoresOwnCount() throws Exception {
        // A price change or a flash sale loads and saves the listing while checkout takes units by statement;
        // if the column were in the entity's UPDATE, that save would write back a stale count.
        Column column = StoreProduct.class.getDeclaredField("stockOnHand").getAnnotation(Column.class);
        assertThat(column.name()).isEqualTo("stock_on_hand");
        assertThat(column.updatable()).isFalse();
        assertThat(column.insertable()).as("a listing is created with its first delivery").isTrue();
    }

    @Test
    void theMigrationCreatesTheColumnsTheEntitiesMap() throws Exception {
        String sql = Files.readString(Path.of("src/main/resources/db/migration/V84__store_own_stock.sql"));
        assertThat(sql).contains("ALTER TABLE store_products ADD COLUMN IF NOT EXISTS stock_on_hand INTEGER;");
        assertThat(sql).contains("ALTER TABLE order_items ADD COLUMN IF NOT EXISTS store_stock_taken BOOLEAN NOT NULL DEFAULT FALSE;");
        // Every existing row stays NULL = "sells from the product-wide counts": Dithari's listings are untouched.
        assertThat(sql).doesNotContainPattern("SET stock_on_hand = 0");
        Column taken = OrderItem.class.getDeclaredField("storeStockTaken").getAnnotation(Column.class);
        assertThat(taken.name()).isEqualTo("store_stock_taken");
        assertThat(taken.nullable()).isFalse();
        assertThat(OrderItem.class.getDeclaredField("storeStockTaken").getType()).isEqualTo(boolean.class);
        assertThat(StoreProduct.class.getDeclaredField("stockOnHand").getType()).isEqualTo(Integer.class);
    }

    @Test
    void anErpNextImportHasNoWayToReachAStoresStock() {
        // It refreshes products.stock_quantity / available_quantity (Dithari's own counts) and nothing else; it
        // does not even hold a store repository, so no import or sync can overwrite a distributor's units.
        for (Constructor<?> ctor : ErpProductImportService.class.getConstructors()) {
            assertThat(ctor.getParameterTypes()).doesNotContain(StoreProductRepository.class, StoreProductVariantRepository.class);
        }
    }

    @Test
    void theErpNextOrderPushLeavesADistributorsOwnSalesOut() throws Exception {
        OrderRepository orders = mock(OrderRepository.class);
        OrderItemRepository items = mock(OrderItemRepository.class);
        ErpNextClient client = mock(ErpNextClient.class);
        ErpOrderSyncService sync = build(ErpOrderSyncService.class, orders, items, client,
                mock(PlatformTransactionManager.class));
        Order order = new Order();
        order.setId(UUID.randomUUID());
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));
        OrderItem line = new OrderItem();
        line.setProductSku("LAPTOP-1");
        line.setQuantity(1);
        line.setStoreStockTaken(true);
        when(items.findAllByOrderId(order.getId())).thenReturn(List.of(line));

        String outcome = sync.syncOrder(order.getId());

        assertThat(outcome).startsWith("Skipped");
        verifyNoInteractions(client);
        assertThat(order.getErpSyncError()).isNull();
    }

    @Test
    void theStorefrontShowsADistributorStoresOwnUnits() throws Exception {
        StoreProductRepository listings = mock(StoreProductRepository.class);
        ProductService products = build(ProductService.class, listings);
        UUID distributorStore = UUID.randomUUID();
        UUID dithariStore = UUID.randomUUID();
        ProductResponse inIndia = response(distributorStore, "OUT_OF_STOCK", 0);
        ProductResponse soldOutThere = response(distributorStore, "IN_STOCK", 50);
        ProductResponse inDubai = response(dithariStore, "IN_STOCK", 7);
        when(listings.findOwnStockByProductIds(any())).thenReturn(List.of(
                new Object[]{distributorStore, inIndia.getId(), 4},
                new Object[]{distributorStore, soldOutThere.getId(), 0}));

        Method overlay = ProductService.class.getDeclaredMethod("applyStoreOwnStock", List.class);
        overlay.setAccessible(true);
        overlay.invoke(products, List.of(inIndia, soldOutThere, inDubai));

        assertThat(inIndia.getAvailabilityStatus()).isEqualTo("IN_STOCK");
        assertThat(inIndia.getAvailableQuantity()).isEqualTo(4);
        assertThat(soldOutThere.getAvailabilityStatus()).isEqualTo("OUT_OF_STOCK");
        assertThat(soldOutThere.getAvailableQuantity()).isZero();
        // Priced from a Dithari store: exactly as it was.
        assertThat(inDubai.getAvailabilityStatus()).isEqualTo("IN_STOCK");
        assertThat(inDubai.getAvailableQuantity()).isEqualTo(7);
    }

    @Test
    void responsesWithNoStoreCostNoQuery() throws Exception {
        StoreProductRepository listings = mock(StoreProductRepository.class);
        ProductService products = build(ProductService.class, listings);
        Method overlay = ProductService.class.getDeclaredMethod("applyStoreOwnStock", List.class);
        overlay.setAccessible(true);
        overlay.invoke(products, List.of(response(null, "IN_STOCK", 3)));
        verify(listings, never()).findOwnStockByProductIds(any());
    }

    private static ProductResponse response(UUID storeId, String availability, Integer available) {
        ProductResponse r = new ProductResponse();
        r.setId(UUID.randomUUID());
        r.setStoreId(storeId);
        r.setAvailabilityStatus(availability);
        r.setAvailableQuantity(available);
        return r;
    }

    @Test
    void theGoodsComingBackPutADistributorOrdersUnitsBackInTheStore() throws Exception {
        RefundRequestRepository requests = mock(RefundRequestRepository.class);
        OrderRepository orders = mock(OrderRepository.class);
        StockReservationService stock = mock(StockReservationService.class);
        RefundRequestService refunds = build(RefundRequestService.class, requests, orders, stock);
        RefundRequest request = new RefundRequest();
        request.setId(UUID.randomUUID());
        request.setOrderId(UUID.randomUUID());
        request.setStatus(RefundRequestStatus.DROPOFF_SELECTED);
        when(requests.findById(request.getId())).thenReturn(Optional.of(request));
        when(requests.save(any(RefundRequest.class))).thenAnswer(call -> call.getArgument(0));
        Order order = new Order();
        order.setId(request.getOrderId());
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));
        when(stock.returnToStoreStock(order)).thenReturn(true);

        refunds.markReceived(request.getId(), UUID.randomUUID());

        verify(stock).returnToStoreStock(order);
        verify(orders).save(order);
        assertThat(request.getStatus()).isEqualTo(RefundRequestStatus.RECEIVED);
    }

    @Test
    void aDithariOrderComingBackIsNotSavedForStock() throws Exception {
        RefundRequestRepository requests = mock(RefundRequestRepository.class);
        OrderRepository orders = mock(OrderRepository.class);
        StockReservationService stock = mock(StockReservationService.class);
        RefundRequestService refunds = build(RefundRequestService.class, requests, orders, stock);
        RefundRequest request = new RefundRequest();
        request.setId(UUID.randomUUID());
        request.setOrderId(UUID.randomUUID());
        request.setStatus(RefundRequestStatus.COURIER_REQUESTED);
        when(requests.findById(request.getId())).thenReturn(Optional.of(request));
        when(requests.save(any(RefundRequest.class))).thenAnswer(call -> call.getArgument(0));
        Order order = new Order();
        order.setId(request.getOrderId());
        when(orders.findById(order.getId())).thenReturn(Optional.of(order));
        when(stock.returnToStoreStock(order)).thenReturn(false);

        refunds.markReceived(request.getId(), UUID.randomUUID());

        verify(orders, never()).save(any());
    }
}
