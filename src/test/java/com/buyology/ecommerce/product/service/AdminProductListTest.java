package com.buyology.ecommerce.product.service;

import com.buyology.ecommerce.common.response.ApiResponse;
import com.buyology.ecommerce.common.response.PageResponse;
import com.buyology.ecommerce.product.domain.ProductCategory;
import com.buyology.ecommerce.product.dto.ProductResponse;
import com.buyology.ecommerce.product.repository.ProductCategoryRepository;
import com.buyology.ecommerce.product.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.lang.reflect.Constructor;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The admin product list's new knobs — sort, direction, category subtree — and that a caller passing
 * none of them gets exactly the old list (newest first, no category filter).
 */
class AdminProductListTest {

    private final Object[] mocks;
    private final ProductService service;
    private final ProductRepository productRepository;
    private final ProductCategoryRepository categoryRepository;

    AdminProductListTest() {
        Constructor<?> ctor = ProductService.class.getDeclaredConstructors()[0];
        Class<?>[] types = ctor.getParameterTypes();
        mocks = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            mocks[i] = mock(types[i]);
        }
        try {
            service = (ProductService) ctor.newInstance(mocks);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        productRepository = firstOfType(ProductRepository.class);
        categoryRepository = firstOfType(ProductCategoryRepository.class);
        when(productRepository.searchAdminSorted(anyString(), any(), anyBoolean(), any(), anyString(),
                anyString(), anyString(), any(Pageable.class)))
                .thenAnswer(inv -> new PageImpl<>(List.of(), inv.getArgument(7, Pageable.class), 0));
    }

    @SuppressWarnings("unchecked")
    private <T> T firstOfType(Class<T> type) {
        for (Object m : mocks) {
            if (type.isInstance(m)) return (T) m;
        }
        throw new IllegalStateException("no ctor param of type " + type);
    }

    private static ProductCategory category(UUID id, ProductCategory parent) {
        ProductCategory c = new ProductCategory();
        ReflectionTestUtils.setField(c, "id", id);
        c.setParent(parent);
        return c;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private Collection<UUID> capturedCategoryIds() {
        ArgumentCaptor<Collection> ids = ArgumentCaptor.forClass(Collection.class);
        verify(productRepository).searchAdminSorted(anyString(), any(), anyBoolean(), ids.capture(),
                anyString(), anyString(), anyString(), any(Pageable.class));
        return ids.getValue();
    }

    @Test
    void theOldCallIsStillNewestFirstWithNoCategoryFilter() {
        ResponseEntity<ApiResponse<PageResponse<ProductResponse>>> res =
                service.getAllProductsAdminPaged("en", "  mac  ", "all", 0, 20);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(productRepository).searchAdminSorted(eq("mac"), eq(null), eq(false), any(), eq("EN"),
                eq("createdAt"), eq("desc"), pageable.capture());
        assertTrue(pageable.getValue().getSort().isUnsorted(), "the ORDER BY belongs to the query");
        assertEquals(20, pageable.getValue().getPageSize());
        assertFalse(capturedCategoryIds().isEmpty(), "an IN list must never be bound empty");
        assertEquals(0, res.getBody().getData().totalElements());
    }

    @Test
    void sortAndDirectionReachTheQueryValidated() {
        service.getAllProductsAdminPaged("AZ", null, "ACTIVE", null, "Quantity", null, 2, 500);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(productRepository).searchAdminSorted(eq(""), eq("ACTIVE"), eq(false), any(), eq("AZ"),
                eq("quantity"), eq("asc"), pageable.capture());
        assertEquals(2, pageable.getValue().getPageNumber());
        assertEquals(100, pageable.getValue().getPageSize(), "page size stays capped");
    }

    @Test
    void anUnknownSortIsA400AndNeverQueries() {
        assertThrows(IllegalArgumentException.class,
                () -> service.getAllProductsAdminPaged("EN", null, null, null, "price", null, 0, 20));
        verify(productRepository, never()).searchAdminSorted(anyString(), any(), anyBoolean(), any(),
                anyString(), anyString(), anyString(), any(Pageable.class));
    }

    @Test
    void aCategoryFilterCoversItsWholeSubtree() {
        UUID computers = UUID.randomUUID();
        UUID laptops = UUID.randomUUID();
        UUID gaming = UUID.randomUUID();
        UUID audio = UUID.randomUUID();
        ProductCategory computersCat = category(computers, null);
        ProductCategory laptopsCat = category(laptops, computersCat);
        when(categoryRepository.findAll()).thenReturn(List.of(
                computersCat, laptopsCat, category(gaming, laptopsCat), category(audio, null)));

        service.getAllProductsAdminPaged("EN", null, null, computers, "category", "desc", 0, 20);

        verify(productRepository).searchAdminSorted(eq(""), eq(null), eq(true), any(), eq("EN"),
                eq("category"), eq("desc"), any(Pageable.class));
        assertEquals(Set.of(computers, laptops, gaming), Set.copyOf(capturedCategoryIds()));
    }

    @Test
    void anUnknownCategoryIsA400() {
        when(categoryRepository.findAll()).thenReturn(List.of(category(UUID.randomUUID(), null)));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> service.getAllProductsAdminPaged("EN", null, null, UUID.randomUUID(), null, null, 0, 20));
        assertTrue(e.getMessage().startsWith("Category not found"));
    }

    @Test
    void thePageEnvelopeReportsTheQueryTotals() {
        when(productRepository.searchAdminSorted(anyString(), any(), anyBoolean(), any(), anyString(),
                anyString(), anyString(), any(Pageable.class)))
                .thenAnswer(inv -> {
                    Page<com.buyology.ecommerce.product.domain.Product> empty =
                            new PageImpl<>(List.of(), inv.getArgument(7, Pageable.class), 45);
                    return empty;
                });

        PageResponse<ProductResponse> page = service
                .getAllProductsAdminPaged("EN", null, null, null, "name", "asc", 1, 20)
                .getBody().getData();

        assertEquals(45, page.totalElements());
        assertEquals(3, page.totalPages());
        assertEquals(1, page.page());
    }
}
