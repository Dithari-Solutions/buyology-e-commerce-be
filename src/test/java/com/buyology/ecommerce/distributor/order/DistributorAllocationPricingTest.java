package com.buyology.ecommerce.distributor.order;

import com.buyology.ecommerce.common.utils.BusinessZone;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocation;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationRepository;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutLineInput;
import com.buyology.ecommerce.distributor.order.domain.DeliveryOption;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderUnitRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService;
import com.buyology.ecommerce.distributor.order.service.DistributorPricingService.PricedCart;
import com.buyology.ecommerce.distributor.packages.DistributorPackageRepository;
import com.buyology.ecommerce.distributor.packages.DistributorPackageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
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
 * Checkout lines drawn from an allocation (its agreed price, its reserved units), the allocation's units held out
 * of everyone's general stock, and the prices of an accepted quote.
 */
class DistributorAllocationPricingTest {

    private static final UUID COMPANY = UUID.randomUUID();

    private final DistributorCatalogItemRepository items = mock(DistributorCatalogItemRepository.class);
    private final DistributorOrderUnitRepository units = mock(DistributorOrderUnitRepository.class);
    private final DistributorPackageRepository packages = mock(DistributorPackageRepository.class);
    private final DistributorPackageService packageService = mock(DistributorPackageService.class);
    private final DistributorAllocationRepository allocationRepository = mock(DistributorAllocationRepository.class);
    private final DistributorAllocationService allocations = mock(DistributorAllocationService.class);
    private final DistributorProperties props = new DistributorProperties();
    private DistributorPricingService pricing;
    private DistributorCatalogService catalog;

    private final DistributorCatalogItem laptop = item("LAPTOP-1", "1000.00", 100);
    private final Map<UUID, DistributorCatalogItem> byId = new HashMap<>();
    private final DistributorAllocation allocation = new DistributorAllocation();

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
        catalog = new DistributorCatalogService(items, units, props, mock(DistributorAudit.class), allocationRepository);
        pricing = new DistributorPricingService(items, catalog, packages, packageService, props, allocations);
        byId.put(laptop.getId(), laptop);
        laptop.setMinOrderQty(10);
        when(items.findByIdIn(anyCollection())).thenAnswer(call -> {
            List<DistributorCatalogItem> out = new ArrayList<>();
            for (Object id : (java.util.Collection<?>) call.getArgument(0)) if (byId.containsKey(id)) out.add(byId.get(id));
            return out;
        });
        when(units.reservedUnits(anyCollection(), anyCollection())).thenReturn(List.of());
        when(packageService.linesOf(anyCollection())).thenReturn(Map.of());
        when(packageService.itemsFor(anyCollection())).thenAnswer(call -> new HashMap<>());
        when(packageService.orderedBy(any(), anyCollection())).thenReturn(Map.of());

        allocation.setId(UUID.randomUUID());
        allocation.setNumber("AL-261129-0001");
        allocation.setCompanyId(COMPANY);
        allocation.setCatalogItemId(laptop.getId());
        allocation.setItemCode("LAPTOP-1");
        allocation.setAllocatedUnits(60);
        allocation.setOrderedUnits(20);
        allocation.setUnitPrice(new BigDecimal("900.00"));
        allocation.setListUnitPrice(new BigDecimal("1000.00"));
        allocation.setStatus(DistributorAllocation.Status.ACTIVE);
        allocation.setReservedUntil(LocalDate.now(BusinessZone.ID).plusDays(10));
        when(allocations.resolve(any(), anyCollection())).thenReturn(Map.of("AL-261129-0001", allocation));
        // The allocation still holds its 40 units out of the general stock.
        when(allocationRepository.heldUnits(anyCollection(), any(LocalDate.class))).thenReturn(List.<Object[]>of(new Object[]{"LAPTOP-1", 40L}));
    }

    private CheckoutLineInput fromAllocation(int qty) {
        return new CheckoutLineInput("product", laptop.getId(), qty, null, "AL-261129-0001");
    }

    @Test
    void anAllocationLineIsPricedAtTheAgreedPriceWithItsOwnKeyAndNoMoq() {
        PricedCart cart = pricing.price(COMPANY, "IND", List.of(fromAllocation(5)), DeliveryOption.PICKUP);

        assertThat(cart.ok()).as(cart.problems().toString()).isTrue();
        var line = cart.lines().get(0);
        assertThat(line.unitPrice()).isEqualByComparingTo("900.00");
        assertThat(line.listUnitPrice()).isEqualByComparingTo("1000.00");
        assertThat(line.key()).isEqualTo("allocation:AL-261129-0001");
        assertThat(line.allocationId()).isEqualTo(allocation.getId());
        assertThat(cart.units().get(0).units()).isEqualTo(5);
    }

    @Test
    void theAllocationsUnitsLeaveTheGeneralStockForEveryone() {
        assertThat(catalog.available(List.of(laptop)).get("LAPTOP-1")).isEqualTo(60);
        PricedCart cart = pricing.price(COMPANY, "IND",
                List.of(new CheckoutLineInput("product", laptop.getId(), 70, null)), DeliveryOption.PICKUP);
        assertThat(cart.problems()).extracting(DistributorPricingService.Problem::code).contains("insufficient_stock");
    }

    @Test
    void allocationUnitsComeFromTheReservationNotTheGeneralStock() {
        // 60 in the general stock and 40 on the allocation: both can be ordered in one cart.
        PricedCart cart = pricing.price(COMPANY, "IND",
                List.of(new CheckoutLineInput("product", laptop.getId(), 60, null), fromAllocation(40)), DeliveryOption.PICKUP);
        assertThat(cart.ok()).as(cart.problems().toString()).isTrue();
        assertThat(cart.lines()).hasSize(2);
        assertThat(cart.totals().subtotal()).isEqualByComparingTo("96000.00");
    }

    @Test
    void moreThanIsLeftOnTheAllocationIsAProblem() {
        PricedCart cart = pricing.price(COMPANY, "IND", List.of(fromAllocation(41)), DeliveryOption.PICKUP);
        assertThat(cart.problems()).extracting(DistributorPricingService.Problem::code).contains("allocation_exceeded");
        assertThat(cart.problems().get(0).details()).containsEntry("remaining", 40);
    }

    @Test
    void anUnknownOrEndedAllocationCannotBeOrderedFrom() {
        when(allocations.resolve(any(), anyCollection())).thenReturn(Map.of());
        assertThat(pricing.price(COMPANY, "IND", List.of(fromAllocation(1)), DeliveryOption.PICKUP).problems())
                .extracting(DistributorPricingService.Problem::code).containsExactly("allocation_unavailable");

        when(allocations.resolve(any(), anyCollection())).thenReturn(Map.of("AL-261129-0001", allocation));
        allocation.setReservedUntil(LocalDate.now(BusinessZone.ID).minusDays(1));
        assertThat(pricing.price(COMPANY, "IND", List.of(fromAllocation(1)), DeliveryOption.PICKUP).problems())
                .extracting(DistributorPricingService.Problem::code).containsExactly("allocation_unavailable");
    }

    @Test
    void anAllocationIsForItsOwnItemOnly() {
        DistributorCatalogItem other = item("MOUSE-1", "20.00", 100);
        byId.put(other.getId(), other);
        PricedCart cart = pricing.price(COMPANY, "IND",
                List.of(new CheckoutLineInput("product", other.getId(), 1, null, "AL-261129-0001")), DeliveryOption.PICKUP);
        assertThat(cart.problems()).extracting(DistributorPricingService.Problem::code).containsExactly("allocation_unavailable");
    }

    @Test
    void aQuotedLineUsesTheOfferedPriceAndWaivesTheMoq() {
        UUID quoteId = UUID.randomUUID();
        var terms = new DistributorPricingService.QuoteTerms(quoteId, "Q-261129-0003",
                Map.of("product:" + laptop.getId(), new BigDecimal("850.00")));
        PricedCart cart = pricing.price(COMPANY, "IND", List.of(new CheckoutLineInput("product", laptop.getId(), 3, null)),
                DeliveryOption.PICKUP, terms);
        assertThat(cart.ok()).as(cart.problems().toString()).isTrue();
        assertThat(cart.lines().get(0).unitPrice()).isEqualByComparingTo("850.00");
        assertThat(cart.lines().get(0).listUnitPrice()).isEqualByComparingTo("1000.00");
        assertThat(cart.lines().get(0).quoteNumber()).isEqualTo("Q-261129-0003");
        // Without the quote the same line is below the minimum order quantity.
        assertThat(pricing.price(COMPANY, "IND", List.of(new CheckoutLineInput("product", laptop.getId(), 3, null)),
                DeliveryOption.PICKUP).problems()).extracting(DistributorPricingService.Problem::code).contains("moq");
    }
}
