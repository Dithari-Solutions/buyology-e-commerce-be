package com.buyology.ecommerce.distributor.order;

import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutInput;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutLineInput;
import com.buyology.ecommerce.distributor.order.domain.DeliveryOption;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderUnitRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService.PricedCart;
import com.buyology.ecommerce.distributor.packages.DistributorPackage;
import com.buyology.ecommerce.distributor.packages.DistributorPackageLine;
import com.buyology.ecommerce.distributor.packages.DistributorPackageRepository;
import com.buyology.ecommerce.distributor.packages.DistributorPackageService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The server prices every order itself: catalog price (override, price list, standard rate), package
 * price, delivery, VAT. What a client says a line costs is not even read.
 */
class DistributorPricingServiceTest {

    private static final UUID COMPANY = UUID.randomUUID();

    private final DistributorCatalogItemRepository items = mock(DistributorCatalogItemRepository.class);
    private final DistributorOrderUnitRepository units = mock(DistributorOrderUnitRepository.class);
    private final DistributorPackageRepository packages = mock(DistributorPackageRepository.class);
    private final DistributorPackageService packageService = mock(DistributorPackageService.class);
    private final DistributorProperties props = new DistributorProperties();
    private DistributorPricingService pricing;
    private final com.buyology.ecommerce.distributor.allocation.DistributorAllocationRepository allocationRepository =
            mock(com.buyology.ecommerce.distributor.allocation.DistributorAllocationRepository.class);
    private final com.buyology.ecommerce.distributor.allocation.DistributorAllocationService allocations =
            mock(com.buyology.ecommerce.distributor.allocation.DistributorAllocationService.class);

    private final DistributorCatalogItem laptop = item("LAPTOP-1", "1000.00", 10);
    private final DistributorCatalogItem mouse = item("MOUSE-1", "20.00", 100);
    private final Map<UUID, DistributorCatalogItem> byId = new HashMap<>();
    private final Map<String, Integer> reserved = new HashMap<>();

    private static DistributorCatalogItem item(String code, String price, int stock) {
        DistributorCatalogItem item = new DistributorCatalogItem();
        item.setId(UUID.randomUUID());
        item.setItemCode(code);
        item.setName(code + " name");
        item.setErpPrice(new BigDecimal(price));
        item.setErpPriceCurrency("USD");
        item.setErpStock(stock);
        return item;
    }

    @BeforeEach
    void setUp() {
        DistributorCatalogService catalog = new DistributorCatalogService(items, units, props, mock(DistributorAudit.class),
                allocationRepository);
        pricing = new DistributorPricingService(items, catalog, packages, packageService, props, allocations);
        byId.put(laptop.getId(), laptop);
        byId.put(mouse.getId(), mouse);
        when(items.findByIdIn(anyCollection())).thenAnswer(call -> {
            List<DistributorCatalogItem> out = new ArrayList<>();
            for (Object id : (java.util.Collection<?>) call.getArgument(0)) {
                if (byId.containsKey(id)) out.add(byId.get(id));
            }
            return out;
        });
        when(units.reservedUnits(anyCollection(), anyCollection())).thenAnswer(call -> reserved.entrySet().stream()
                .map(e -> new Object[]{e.getKey(), (long) e.getValue()}).toList());
        when(packageService.linesOf(anyCollection())).thenReturn(Map.of());
        when(packageService.itemsFor(anyCollection())).thenAnswer(call -> new HashMap<>());
        when(packageService.orderedBy(any(), anyCollection())).thenReturn(Map.of());
    }

    private static CheckoutLineInput product(DistributorCatalogItem item, int qty) {
        return new CheckoutLineInput("product", item.getId(), qty, null);
    }

    @Test
    void pricesLinesDeliveryAndVat() {
        PricedCart cart = pricing.price(COMPANY, "IND", List.of(product(laptop, 2), product(mouse, 5)), DeliveryOption.STANDARD);

        assertThat(cart.ok()).isTrue();
        assertThat(cart.lines()).hasSize(2);
        assertThat(cart.lines().get(0).unitPrice()).isEqualByComparingTo("1000.00");
        assertThat(cart.lines().get(0).lineTotal()).isEqualByComparingTo("2000.00");
        assertThat(cart.totals().subtotal()).isEqualByComparingTo("2100.00");
        assertThat(cart.totals().shipping()).isEqualByComparingTo("49.00");
        // 5% of goods and delivery: (2100 + 49) * 0.05 = 107.45
        assertThat(cart.totals().vat()).isEqualByComparingTo("107.45");
        assertThat(cart.totals().total()).isEqualByComparingTo("2256.45");
        assertThat(cart.currency()).isEqualTo("USD");
    }

    @Test
    void pickupIsFreeAndFreightHasItsFee() {
        assertThat(pricing.price(COMPANY, "IND", List.of(product(mouse, 1)), DeliveryOption.PICKUP).totals().shipping())
                .isEqualByComparingTo("0");
        assertThat(pricing.price(COMPANY, "IND", List.of(product(mouse, 1)), DeliveryOption.FREIGHT).totals().shipping())
                .isEqualByComparingTo("390");
    }

    @Test
    void clientPricesInTheJsonAreIgnored() throws Exception {
        String json = "{\"lines\":[{\"kind\":\"product\",\"itemId\":\"" + laptop.getId()
                + "\",\"quantity\":1,\"unitPrice\":0.01,\"lineTotal\":0.01,\"listUnitPrice\":0.01}],"
                + "\"totals\":{\"total\":0.01},\"deliveryOption\":\"pickup\"}";
        CheckoutInput input = new ObjectMapper().readValue(json, CheckoutInput.class);
        PricedCart cart = pricing.price(COMPANY, "IND", input.lines(), DeliveryOption.PICKUP);
        assertThat(cart.lines().get(0).unitPrice()).isEqualByComparingTo("1000.00");
        assertThat(cart.totals().total()).isEqualByComparingTo("1050.00");
    }

    @Test
    void theOverrideWinsAndAForeignPriceListIsIgnored() {
        laptop.setPriceOverride(new BigDecimal("899.99"));
        mouse.setErpPriceCurrency("AED");
        mouse.setStandardRate(new BigDecimal("18.00"));
        assertThat(new DistributorProperties().getErp().isUseStandardRate()).as("the fallback ships off").isFalse();
        props.getErp().setUseStandardRate(true);
        PricedCart cart = pricing.price(COMPANY, "IND", List.of(product(laptop, 1), product(mouse, 1)), DeliveryOption.PICKUP);
        assertThat(cart.lines().get(0).unitPrice()).isEqualByComparingTo("899.99");
        assertThat(cart.lines().get(1).unitPrice()).as("AED price list ignored, standard rate used").isEqualByComparingTo("18.00");

        props.getErp().setUseStandardRate(false);
        PricedCart noFallback = pricing.price(COMPANY, "IND", List.of(product(mouse, 1)), DeliveryOption.PICKUP);
        assertThat(noFallback.problems()).extracting(DistributorPricingService.Problem::code).containsExactly("item_unavailable");
    }

    @Test
    void hiddenDisabledAndUnknownItemsCannotBeBought() {
        laptop.setHidden(true);
        mouse.setErpDisabled(true);
        PricedCart cart = pricing.price(COMPANY, "IND", List.of(product(laptop, 1), product(mouse, 1),
                new CheckoutLineInput("product", UUID.randomUUID(), 1, null)), DeliveryOption.PICKUP);
        assertThat(cart.problems()).extracting(DistributorPricingService.Problem::code)
                .containsExactly("item_unavailable", "item_unavailable", "item_unavailable");
    }

    @Test
    void theMinimumOrderQuantity() {
        mouse.setMinOrderQty(10);
        PricedCart cart = pricing.price(COMPANY, "IND", List.of(product(mouse, 9)), DeliveryOption.PICKUP);
        assertThat(cart.problems()).singleElement().satisfies(p -> {
            assertThat(p.code()).isEqualTo("moq");
            assertThat(p.details()).containsEntry("moq", 10);
        });
    }

    @Test
    void stockCountsOpenOrdersAndDuplicateLines() {
        reserved.put("LAPTOP-1", 7);
        // 10 in ERPNext, 7 promised: 3 left, and two lines of 2 are 4.
        PricedCart cart = pricing.price(COMPANY, "IND", List.of(product(laptop, 2), product(laptop, 2)), DeliveryOption.PICKUP);
        assertThat(cart.lines()).hasSize(1);
        assertThat(cart.lines().get(0).quantity()).isEqualTo(4);
        assertThat(cart.problems()).singleElement().satisfies(p -> {
            assertThat(p.code()).isEqualTo("insufficient_stock");
            assertThat(p.details()).containsEntry("requested", 4).containsEntry("available", 3);
        });
    }

    @Test
    void aPackageIsPricedAtItsPriceAndSpreadOverItsItems() {
        DistributorPackage bundle = new DistributorPackage();
        bundle.setId(UUID.randomUUID());
        bundle.setCode("PKG-1");
        bundle.setName("Starter bundle");
        bundle.setPrice(new BigDecimal("1900.00"));
        bundle.setStatus(DistributorPackage.Status.PUBLISHED);
        List<DistributorPackageLine> lines = List.of(new DistributorPackageLine(bundle.getId(), "LAPTOP-1", 2, 0),
                new DistributorPackageLine(bundle.getId(), "MOUSE-1", 5, 1));
        when(packages.findByIdIn(anyCollection())).thenReturn(List.of(bundle));
        when(packageService.linesOf(anyCollection())).thenReturn(Map.of(bundle.getId(), lines));
        when(packageService.itemsFor(anyCollection())).thenAnswer(call -> new HashMap<>(Map.of("LAPTOP-1", laptop, "MOUSE-1", mouse)));

        PricedCart cart = pricing.price(COMPANY, "IND",
                List.of(new CheckoutLineInput("package", bundle.getId(), 2, null), product(mouse, 3)), DeliveryOption.PICKUP);

        assertThat(cart.ok()).isTrue();
        DistributorPricingService.PricedLine pkgLine = cart.lines().get(0);
        assertThat(pkgLine.unitPrice()).isEqualByComparingTo("1900.00");
        assertThat(pkgLine.listUnitPrice()).as("the same items bought separately").isEqualByComparingTo("2100.00");
        assertThat(pkgLine.unitsPerItem()).isEqualTo(7);
        assertThat(pkgLine.lineTotal()).isEqualByComparingTo("3800.00");
        // Units per item: 4 laptops; 10 mice in the packages + 3 single.
        Map<String, DistributorPricingService.UnitLine> unitsByCode = new HashMap<>();
        cart.units().forEach(u -> unitsByCode.put(u.itemCode(), u));
        assertThat(unitsByCode.get("LAPTOP-1").units()).isEqualTo(4);
        assertThat(unitsByCode.get("MOUSE-1").units()).isEqualTo(13);
        // The ERPNext rates add up to what the distributor pays.
        BigDecimal erpTotal = cart.units().stream().map(u -> u.rate().multiply(BigDecimal.valueOf(u.units())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(erpTotal.subtract(cart.totals().subtotal()).abs()).isLessThanOrEqualTo(new BigDecimal("0.10"));
    }

    @Test
    void aPackageOverItsLimitOrUnpublishedIsAProblem() {
        DistributorPackage bundle = new DistributorPackage();
        bundle.setId(UUID.randomUUID());
        bundle.setCode("PKG-2");
        bundle.setName("Limited");
        bundle.setPrice(new BigDecimal("100.00"));
        bundle.setStatus(DistributorPackage.Status.PUBLISHED);
        bundle.setMaxPerDistributor(2);
        List<DistributorPackageLine> lines = List.of(new DistributorPackageLine(bundle.getId(), "MOUSE-1", 1, 0));
        when(packages.findByIdIn(anyCollection())).thenReturn(List.of(bundle));
        when(packageService.linesOf(anyCollection())).thenReturn(Map.of(bundle.getId(), lines));
        when(packageService.itemsFor(anyCollection())).thenAnswer(call -> new HashMap<>(Map.of("MOUSE-1", mouse)));
        when(packageService.orderedBy(any(), anyCollection())).thenReturn(Map.of(bundle.getId(), 1L));

        PricedCart overLimit = pricing.price(COMPANY, "IND", List.of(new CheckoutLineInput("package", bundle.getId(), 2, null)),
                DeliveryOption.PICKUP);
        assertThat(overLimit.problems()).singleElement().satisfies(p -> {
            assertThat(p.code()).isEqualTo("package_limit");
            assertThat(p.details()).containsEntry("remaining", 1);
        });

        bundle.setStatus(DistributorPackage.Status.ARCHIVED);
        PricedCart archived = pricing.price(COMPANY, "IND", List.of(new CheckoutLineInput("package", bundle.getId(), 1, null)),
                DeliveryOption.PICKUP);
        assertThat(archived.problems()).singleElement().satisfies(p -> {
            assertThat(p.code()).isEqualTo("package_unavailable");
            assertThat(p.details()).containsEntry("reason", "not_published");
        });
    }

    @Test
    void badLinesAreProblemsNotCrashes() {
        PricedCart cart = pricing.price(COMPANY, "IND", List.of(new CheckoutLineInput("gift", UUID.randomUUID(), 1, null),
                new CheckoutLineInput("product", laptop.getId(), 0, null)), DeliveryOption.PICKUP);
        assertThat(cart.problems()).extracting(DistributorPricingService.Problem::code).containsOnly("order_invalid");
        assertThat(cart.lines()).isEmpty();
    }
}
