package com.buyology.ecommerce.revenue.service;

import com.buyology.ecommerce.currency.service.CurrencyExchangeService;
import com.buyology.ecommerce.order.repository.OrderItemRepository;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.domain.ProductCategory;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductTranslationRepository;
import com.buyology.ecommerce.revenue.dto.ProductSalesReportResponse;
import com.buyology.ecommerce.revenue.dto.ProductSalesReportResponse.ProductSalesRow;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Sales per product: the window, the currency fold, the ranking, and products that no longer exist. */
class SalesReportServiceTest {

    private static final LocalDate FROM = LocalDate.of(2026, 11, 1);
    private static final LocalDate TO = LocalDate.of(2026, 11, 30);
    private static final Instant FROM_I = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant TO_I = Instant.parse("2026-12-01T00:00:00Z");

    private final OrderItemRepository items = mock(OrderItemRepository.class);
    private final ProductRepository products = mock(ProductRepository.class);
    private final ProductTranslationRepository translations = mock(ProductTranslationRepository.class);
    private final CurrencyExchangeService fx = mock(CurrencyExchangeService.class);
    private final SalesReportService service = new SalesReportService(items, products, translations, fx);

    private final List<Object[]> rows = new ArrayList<>();

    SalesReportServiceTest() {
        when(items.productSalesTotals(any(), any(), any())).thenReturn(rows);
        when(translations.findTitleRowsByProductIds(anyList())).thenReturn(List.of());
        when(products.findAllById(any())).thenReturn(List.of());
    }

    /** [product_id (text), currency, product_sku, units, orders, revenue], as the native query returns it. */
    private void row(UUID productId, String currency, String sku, long units, long orders, String revenue) {
        rows.add(new Object[]{productId.toString(), currency, sku, units, orders, new BigDecimal(revenue)});
    }

    private static Product product(UUID id, String sku, UUID categoryId) {
        Product p = new Product();
        p.setId(id);
        p.setSku(sku);
        ProductCategory c = new ProductCategory();
        ReflectionTestUtils.setField(c, "id", categoryId);
        p.setCategory(c);
        return p;
    }

    // ── The window ───────────────────────────────────────────────────────────

    @Test
    void theWindowIsWholeUtcDaysWithToInclusive() {
        UUID store = UUID.randomUUID();
        when(items.countSalesOrders(FROM_I, TO_I, store.toString())).thenReturn(0L);

        ProductSalesReportResponse r = service.productSales(FROM, TO, store, "EN");

        verify(items).productSalesTotals(FROM_I, TO_I, store.toString());
        assertEquals(FROM, r.from());
        assertEquals(TO, r.to());
        assertEquals("AED", r.currency());
        assertTrue(r.products().isEmpty());
        assertEquals(0, r.totalOrders());
        assertEquals(BigDecimal.ZERO, r.totalRevenue());
    }

    @Test
    void noStoreMeansEveryStore() {
        service.productSales(FROM, TO, null, "EN");

        verify(items).productSalesTotals(eq(FROM_I), eq(TO_I), isNull());
        verify(items).countSalesOrders(eq(FROM_I), eq(TO_I), isNull());
    }

    @Test
    void aSingleDayIsAllowed() {
        service.productSales(FROM, FROM, null, "EN");

        verify(items).productSalesTotals(FROM_I, Instant.parse("2026-11-02T00:00:00Z"), null);
    }

    @Test
    void fromAfterToIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.productSales(TO, FROM, null, "EN"));
        assertTrue(e.getMessage().contains("from"));
        verifyNoInteractions(items);
    }

    @Test
    void aMissingDateIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> service.productSales(null, TO, null, "EN"));
        assertThrows(IllegalArgumentException.class, () -> service.productSales(FROM, null, null, "EN"));
    }

    @Test
    void theRangeIsCappedAt366Days() {
        LocalDate start = LocalDate.of(2024, 1, 1);
        service.productSales(start, start.plusDays(365), null, "EN");   // 366 days, a leap year: allowed

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.productSales(start, start.plusDays(366), null, "EN"));
        assertTrue(e.getMessage().contains("366"));
    }

    // ── The figures ──────────────────────────────────────────────────────────

    @Test
    void currenciesAreFoldedIntoAedPerProduct() {
        UUID laptop = UUID.randomUUID();
        UUID category = UUID.randomUUID();
        row(laptop, "AED", "LAP-1", 2, 2, "8000.00");
        row(laptop, "USD", "LAP-1", 1, 1, "1000.00");
        when(fx.convert(new BigDecimal("1000.00"), "USD", "AED")).thenReturn(new BigDecimal("3672.50"));
        when(products.findAllById(any())).thenReturn(List.of(product(laptop, "LAP-1", category)));
        when(translations.findTitleRowsByProductIds(anyList())).thenReturn(List.of(
                new Object[]{laptop, "EN", "ThinkPad X1"},
                new Object[]{laptop, "AZ", "ThinkPad AZ"}));
        when(items.countSalesOrders(any(), any(), any())).thenReturn(3L);

        ProductSalesReportResponse r = service.productSales(FROM, TO, null, "en");

        assertEquals(1, r.products().size());
        ProductSalesRow row = r.products().get(0);
        assertEquals(laptop, row.productId());
        assertEquals("LAP-1", row.sku());
        assertEquals("ThinkPad X1", row.title());
        assertEquals(category, row.categoryId());
        assertEquals(3, row.unitsSold());
        assertEquals(3, row.orders());
        assertEquals(new BigDecimal("11672.50"), row.revenue());
        assertEquals(3, r.totalUnits());
        assertEquals(3, r.totalOrders());
        assertEquals(new BigDecimal("11672.50"), r.totalRevenue());
    }

    @Test
    void anAmountWithNoRateIsKeptRawLikeTheRevenueReport() {
        UUID p = UUID.randomUUID();
        row(p, "XYZ", "P", 1, 1, "50.00");
        when(fx.convert(any(), eq("XYZ"), eq("AED"))).thenThrow(new IllegalStateException("No FX rate"));

        ProductSalesReportResponse r = service.productSales(FROM, TO, null, "EN");

        assertEquals(new BigDecimal("50.00"), r.products().get(0).revenue());
    }

    @Test
    void bestSellersComeFirstThenTheBiggerEarner() {
        UUID few = UUID.randomUUID();
        UUID manyCheap = UUID.randomUUID();
        UUID manyDear = UUID.randomUUID();
        row(few, "AED", "FEW", 1, 1, "9000.00");
        row(manyCheap, "AED", "CHEAP", 5, 4, "100.00");
        row(manyDear, "AED", "DEAR", 5, 2, "500.00");
        when(items.countSalesOrders(any(), any(), any())).thenReturn(6L);

        ProductSalesReportResponse r = service.productSales(FROM, TO, null, "EN");

        assertEquals(List.of("DEAR", "CHEAP", "FEW"), r.products().stream().map(ProductSalesRow::sku).toList());
        assertEquals(11, r.totalUnits());
        assertEquals(6, r.totalOrders(), "distinct orders, not the sum of each product's orders");
        assertEquals(new BigDecimal("9600.00"), r.totalRevenue());
    }

    @Test
    void aProductThatNoLongerExistsKeepsItsSalesUnderTheRecordedSku() {
        UUID purged = UUID.randomUUID();
        row(purged, "AED", "OLD-SKU", 1, 1, "10.00");

        ProductSalesRow row = service.productSales(FROM, TO, null, "EN").products().get(0);

        assertEquals(purged, row.productId());
        assertEquals("OLD-SKU", row.sku());
        assertNull(row.title());
        assertNull(row.categoryId());
    }

    @Test
    void theCurrentSkuWinsOverTheOneRecordedOnTheOrder() {
        UUID p = UUID.randomUUID();
        row(p, "AED", "BEFORE-RENAME", 1, 1, "10.00");
        when(products.findAllById(any())).thenReturn(List.of(product(p, "AFTER-RENAME", UUID.randomUUID())));

        assertEquals("AFTER-RENAME", service.productSales(FROM, TO, null, "EN").products().get(0).sku());
    }
}
