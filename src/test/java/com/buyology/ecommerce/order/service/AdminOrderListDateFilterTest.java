package com.buyology.ecommerce.order.service;

import com.buyology.ecommerce.order.domain.enums.OrderStatus;
import com.buyology.ecommerce.order.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.lang.reflect.Constructor;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The admin order list's creation-date filter: whole UTC days, both ends inclusive, either end open. */
class AdminOrderListDateFilterTest {

    private final Object[] mocks;
    private final OrderService service;
    private final OrderRepository orderRepo;

    AdminOrderListDateFilterTest() {
        Constructor<?> ctor = OrderService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        mocks = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            mocks[i] = types[i].isPrimitive()
                    ? java.lang.reflect.Array.get(java.lang.reflect.Array.newInstance(types[i], 1), 0)
                    : mock(types[i]);
        }
        try {
            service = (OrderService) ctor.newInstance(mocks);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        orderRepo = firstOfType(OrderRepository.class);
        when(orderRepo.findAllWithFilters(any(), any(), any(), any(), any(), any(), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<>(List.of(), inv.getArgument(6, Pageable.class), 0));
    }

    @SuppressWarnings("unchecked")
    private <T> T firstOfType(Class<T> type) {
        for (Object m : mocks) {
            if (type.isInstance(m)) return (T) m;
        }
        throw new IllegalStateException("no ctor param of type " + type);
    }

    @Test
    void bothEndsAreWholeUtcDaysWithToInclusive() {
        UUID store = UUID.randomUUID();

        service.listAllOrders(OrderStatus.PAID, null, store, null,
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), 0, 20);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(orderRepo).findAllWithFilters(eq(OrderStatus.PAID), isNull(), eq(store), isNull(),
                eq(Instant.parse("2026-11-01T00:00:00Z")), eq(Instant.parse("2026-12-01T00:00:00Z")),
                pageable.capture());
        assertEquals(Sort.Direction.DESC, pageable.getValue().getSort().getOrderFor("createdAt").getDirection(),
                "still newest first");
    }

    @Test
    void noDatesMeansNoBoundsLikeBefore() {
        service.listAllOrders(null, null, null, null, 0, 20);

        verify(orderRepo).findAllWithFilters(isNull(), isNull(), isNull(), isNull(),
                eq(OrderService.ORDERS_OPEN_START), eq(OrderService.ORDERS_OPEN_END), any(Pageable.class));
    }

    @Test
    void eitherEndMayBeOpen() {
        service.listAllOrders(null, null, null, null, LocalDate.of(2026, 11, 1), null, 0, 20);
        verify(orderRepo).findAllWithFilters(isNull(), isNull(), isNull(), isNull(),
                eq(Instant.parse("2026-11-01T00:00:00Z")), eq(OrderService.ORDERS_OPEN_END), any(Pageable.class));

        service.listAllOrders(null, null, null, null, null, LocalDate.of(2026, 11, 1), 0, 20);
        verify(orderRepo).findAllWithFilters(isNull(), isNull(), isNull(), isNull(),
                eq(OrderService.ORDERS_OPEN_START), eq(Instant.parse("2026-11-02T00:00:00Z")), any(Pageable.class));
    }

    @Test
    void fromAfterToIsA400() {
        assertThrows(IllegalArgumentException.class, () -> service.listAllOrders(null, null, null, null,
                LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 1), 0, 20));
        verifyNoInteractions(orderRepo);
    }
}
