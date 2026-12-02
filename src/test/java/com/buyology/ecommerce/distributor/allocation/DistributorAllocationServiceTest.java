package com.buyology.ecommerce.distributor.allocation;

import com.buyology.ecommerce.common.utils.BusinessZone;
import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService.CreateInput;
import com.buyology.ecommerce.distributor.allocation.DistributorAllocationService.ReleaseInput;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.DocumentNumbers;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.notification.DistributorCommerceMailer;
import com.buyology.ecommerce.distributor.notification.DistributorNotifier;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderLineRepository;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderRepository;
import com.buyology.ecommerce.distributor.order.service.DistributorOrderCancelledEvent;
import com.buyology.ecommerce.distributor.order.service.DistributorStockLock;
import com.buyology.ecommerce.store.repository.CountryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Allocations: the statuses the dashboard shows, Dithari creating them against free stock, releasing, ordering, cancelling. */
class DistributorAllocationServiceTest {

    private final DistributorAllocationRepository allocations = mock(DistributorAllocationRepository.class);
    private final DistributorAllocationEventRepository events = mock(DistributorAllocationEventRepository.class);
    private final DistributorCatalogItemRepository catalogItems = mock(DistributorCatalogItemRepository.class);
    private final DistributorCatalogService catalog = mock(DistributorCatalogService.class);
    private final DistributorCompanyRepository companies = mock(DistributorCompanyRepository.class);
    private final DistributorOrderLineRepository orderLines = mock(DistributorOrderLineRepository.class);
    private final DistributorOrderRepository orders = mock(DistributorOrderRepository.class);
    private final DistributorStockLock lock = mock(DistributorStockLock.class);
    private final DocumentNumbers numbers = mock(DocumentNumbers.class);
    private final DistributorNotifier notifier = mock(DistributorNotifier.class);
    private final DistributorAllocationService service = new DistributorAllocationService(allocations, events, catalogItems,
            catalog, companies, mock(CountryRepository.class), orderLines, orders, lock, numbers, notifier,
            mock(DistributorCommerceMailer.class), mock(DistributorAudit.class), mock(PlatformTransactionManager.class));

    private final UUID companyId = UUID.randomUUID();
    private final LocalDate today = LocalDate.now(BusinessZone.ID);
    private final DistributorAllocation allocation = new DistributorAllocation();
    private final DistributorPrincipal buyer = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), companyId,
            DistributorMember.Role.BUYER, "Omar", null);

    @BeforeEach
    void setUp() {
        allocation.setId(UUID.randomUUID());
        allocation.setNumber("AL-261129-0007");
        allocation.setCompanyId(companyId);
        allocation.setItemCode("LAPTOP-1");
        allocation.setName("Laptop");
        allocation.setAllocatedUnits(50);
        allocation.setUnitPrice(new BigDecimal("900.00"));
        allocation.setListUnitPrice(new BigDecimal("1000.00"));
        allocation.setCurrency("USD");
        allocation.setStatus(DistributorAllocation.Status.ACTIVE);
        allocation.setReservedUntil(today.plusDays(20));
        when(allocations.findByNumberAndCompanyId("AL-261129-0007", companyId)).thenReturn(Optional.of(allocation));
        when(allocations.save(any(DistributorAllocation.class))).thenAnswer(call -> call.getArgument(0));
        when(events.findByAllocationIdInOrderByOccurredAtAsc(anyCollection())).thenReturn(List.of());
    }

    @Test
    void theStatusesFollowTheDashboard() {
        assertThat(DistributorAllocationService.status(allocation, today)).isEqualTo("active");
        allocation.setReservedUntil(today.plusDays(7));
        assertThat(DistributorAllocationService.status(allocation, today)).isEqualTo("expiring");
        allocation.setReservedUntil(today.minusDays(1));
        assertThat(DistributorAllocationService.status(allocation, today)).isEqualTo("expired");
        allocation.setReservedUntil(today.plusDays(20));
        allocation.setStatus(DistributorAllocation.Status.EXPIRED);
        assertThat(DistributorAllocationService.status(allocation, today)).as("ended by Dithari").isEqualTo("expired");
        allocation.setStatus(DistributorAllocation.Status.ACTIVE);
        allocation.setOrderedUnits(50);
        assertThat(DistributorAllocationService.status(allocation, today)).isEqualTo("fully_ordered");
        allocation.setOrderedUnits(40);
        allocation.setReleasedUnits(10);
        assertThat(DistributorAllocationService.status(allocation, today)).isEqualTo("released");
    }

    @Test
    void releasingGivesUnitsBackAndCannotExceedWhatIsLeft() {
        var view = service.release(buyer, "AL-261129-0007", new ReleaseInput(10, "Lower demand"));
        assertThat(view.releasedUnits()).isEqualTo(10);
        assertThat(view.remainingUnits()).isEqualTo(40);

        assertThatThrownBy(() -> service.release(buyer, "AL-261129-0007", new ReleaseInput(41, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("allocation_exceeded"));
        assertThatThrownBy(() -> service.release(buyer, "AL-261129-0007", new ReleaseInput(0, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("allocation_units"));
        allocation.setReservedUntil(today.minusDays(1));
        assertThatThrownBy(() -> service.release(buyer, "AL-261129-0007", new ReleaseInput(1, null)))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("allocation_unavailable"));
    }

    @Test
    void anotherCompanysAllocationIsNotFound() {
        DistributorPrincipal stranger = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                DistributorMember.Role.OWNER, "X", null);
        assertThatThrownBy(() -> service.get(stranger.companyId(), "AL-261129-0007"))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("not_found"));
    }

    private DistributorCatalogItem item() {
        DistributorCatalogItem item = new DistributorCatalogItem();
        item.setId(UUID.randomUUID());
        item.setItemCode("LAPTOP-1");
        item.setName("Laptop");
        when(catalogItems.findById(item.getId())).thenReturn(Optional.of(item));
        when(catalog.priceOf(item)).thenReturn(new DistributorCatalogService.Price(new BigDecimal("1000.00"), null));
        when(catalog.currency()).thenReturn("USD");
        return item;
    }

    private DistributorCompany company() {
        DistributorCompany company = new DistributorCompany();
        company.setId(companyId);
        company.setStatus(DistributorCompany.Status.ACTIVE);
        when(companies.findById(companyId)).thenReturn(Optional.of(company));
        return company;
    }

    @Test
    void dithariReservesOnlyFreeUnitsUnderTheStockLock() {
        company();
        DistributorCatalogItem item = item();
        when(catalog.available(anyCollection())).thenReturn(Map.of("LAPTOP-1", 30));
        when(numbers.next("AL")).thenReturn("AL-261129-0009");

        assertThatThrownBy(() -> service.adminCreate(new CreateInput(companyId, item.getId(), null, 31, new BigDecimal("900"),
                today.plusDays(10).toString(), null), UUID.randomUUID()))
                .isInstanceOfSatisfying(DistributorException.class, e -> {
                    assertThat(e.getCode()).isEqualTo("insufficient_stock");
                    assertThat(e.getDetails()).containsEntry("available", 30);
                });
        verify(lock, org.mockito.Mockito.times(1)).acquire();

        service.adminCreate(new CreateInput(companyId, item.getId(), null, 30, new BigDecimal("900"),
                today.plusDays(10).toString(), "Q4 launch"), UUID.randomUUID());
        ArgumentCaptor<DistributorAllocation> saved = ArgumentCaptor.forClass(DistributorAllocation.class);
        verify(allocations).save(saved.capture());
        assertThat(saved.getValue().getAllocatedUnits()).isEqualTo(30);
        assertThat(saved.getValue().getListUnitPrice()).isEqualByComparingTo("1000.00");
        assertThat(saved.getValue().getStatus()).isEqualTo(DistributorAllocation.Status.ACTIVE);
        verify(notifier).fanOut(any(), any(), any(), any(), any());
    }

    @Test
    void theReservedDayMustBeTodayToAYearAhead() {
        company();
        DistributorCatalogItem item = item();
        assertThatThrownBy(() -> service.adminCreate(new CreateInput(companyId, item.getId(), null, 1, new BigDecimal("900"),
                today.minusDays(1).toString(), null), UUID.randomUUID()))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getDetails()).containsEntry("field", "reservedUntil"));
        verify(allocations, never()).save(any());
    }

    @Test
    void orderingBooksTheUnitsAndRefusesMoreThanIsLeft() {
        DistributorOrder order = new DistributorOrder();
        order.setId(UUID.randomUUID());
        order.setNumber("DO-261129-0100");
        when(allocations.findByIdIn(anyCollection())).thenReturn(List.of(allocation));

        service.recordOrdered(order, Map.of(allocation.getId(), 20), "Omar");
        assertThat(allocation.getOrderedUnits()).isEqualTo(20);

        assertThatThrownBy(() -> service.recordOrdered(order, Map.of(allocation.getId(), 31), "Omar"))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("allocation_exceeded"));
    }

    @Test
    void aCancelledOrderGivesItsUnitsBackToAnActiveAllocationOnly() {
        UUID orderId = UUID.randomUUID();
        DistributorOrderLine line = new DistributorOrderLine();
        line.setOrderId(orderId);
        line.setAllocationId(allocation.getId());
        line.setQuantity(15);
        when(orderLines.findByOrderIdInOrderByPositionAsc(List.of(orderId))).thenReturn(List.of(line));
        when(allocations.findByIdIn(anyCollection())).thenReturn(List.of(allocation));
        allocation.setOrderedUnits(20);

        service.onOrderCancelled(new DistributorOrderCancelledEvent(orderId, companyId));
        assertThat(allocation.getOrderedUnits()).isEqualTo(5);

        allocation.setStatus(DistributorAllocation.Status.EXPIRED);
        service.onOrderCancelled(new DistributorOrderCancelledEvent(orderId, companyId));
        assertThat(allocation.getOrderedUnits()).as("an ended allocation's units go back to the general stock").isEqualTo(5);
    }
}
