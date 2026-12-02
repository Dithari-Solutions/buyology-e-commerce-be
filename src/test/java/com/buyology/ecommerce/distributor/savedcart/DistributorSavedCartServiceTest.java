package com.buyology.ecommerce.distributor.savedcart;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.PriceTier;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.ProductView;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import com.buyology.ecommerce.distributor.packages.DistributorPackageService;
import com.buyology.ecommerce.distributor.savedcart.DistributorSavedCartService.LineInput;
import com.buyology.ecommerce.distributor.savedcart.DistributorSavedCartService.SaveInput;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Saved carts: per member, validated, and loaded back with today's catalog (unavailable lines set apart). */
class DistributorSavedCartServiceTest {

    private final DistributorSavedCartRepository carts = mock(DistributorSavedCartRepository.class);
    private final DistributorCatalogItemRepository items = mock(DistributorCatalogItemRepository.class);
    private final DistributorCatalogService catalog = mock(DistributorCatalogService.class);
    private final DistributorSavedCartService service = new DistributorSavedCartService(carts, items, catalog,
            mock(DistributorPackageService.class), mock(DistributorAudit.class), new ObjectMapper());

    private final DistributorPrincipal buyer = new DistributorPrincipal(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            DistributorMember.Role.BUYER, "Omar", null);
    private final DistributorCatalogItem laptop = new DistributorCatalogItem();
    private final DistributorCatalogItem gone = new DistributorCatalogItem();

    @BeforeEach
    void setUp() {
        laptop.setId(UUID.randomUUID());
        laptop.setItemCode("LAPTOP-1");
        laptop.setName("Laptop");
        gone.setId(UUID.randomUUID());
        gone.setItemCode("OLD-1");
        gone.setName("Old");
        when(items.findByIdIn(anyCollection())).thenReturn(List.of(laptop, gone));
        when(carts.save(any(DistributorSavedCart.class))).thenAnswer(call -> {
            DistributorSavedCart c = call.getArgument(0);
            if (c.getId() == null) c.setId(UUID.randomUUID());
            return c;
        });
    }

    @Test
    void aCartNeedsANameAndLinesAndDuplicatesAreAddedTogether() {
        assertThatThrownBy(() -> service.create(buyer, new SaveInput(" ", List.of(new LineInput("product", laptop.getId(), 1)))))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("name_required"));
        assertThatThrownBy(() -> service.create(buyer, new SaveInput("Q1", List.of())))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("cart_empty"));

        var saved = service.create(buyer, new SaveInput("Q1 restock", List.of(new LineInput("product", laptop.getId(), 2),
                new LineInput("product", laptop.getId(), 3))));
        assertThat(saved.name()).isEqualTo("Q1 restock");
        assertThat(saved.lines()).hasSize(1);
        assertThat(saved.lines().get(0).quantity()).isEqualTo(5);
        assertThat(saved.lines().get(0).sku()).isEqualTo("LAPTOP-1");
        assertThat(saved.createdBy()).isEqualTo("Omar");
    }

    @Test
    void fiftyIsTheLimit() {
        when(carts.countByMemberId(buyer.memberId())).thenReturn(50L);
        assertThatThrownBy(() -> service.create(buyer, new SaveInput("One more", List.of(new LineInput("product", laptop.getId(), 1)))))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("saved_carts_limit"));
    }

    @Test
    void anotherMembersCartIsNotFound() {
        UUID someoneElses = UUID.randomUUID();
        when(carts.findByIdAndMemberId(someoneElses, buyer.memberId())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.load(buyer, someoneElses))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("not_found"));
    }

    @Test
    void loadingRereadsTheCatalogAndSetsUnavailableLinesApart() throws Exception {
        DistributorSavedCart cart = new DistributorSavedCart();
        cart.setId(UUID.randomUUID());
        cart.setMemberId(buyer.memberId());
        cart.setName("Monthly");
        cart.setLinesJson(new ObjectMapper().writeValueAsString(List.of(
                new DistributorSavedCartService.SavedLine("product", laptop.getId(), "LAPTOP-1", "Laptop", 4),
                new DistributorSavedCartService.SavedLine("product", gone.getId(), "OLD-1", "Old", 1))));
        when(carts.findByIdAndMemberId(cart.getId(), buyer.memberId())).thenReturn(Optional.of(cart));
        when(catalog.available(anyCollection())).thenReturn(Map.of("LAPTOP-1", 12));
        when(catalog.isListed(laptop)).thenReturn(true);
        when(catalog.isListed(gone)).thenReturn(false);
        when(catalog.toProduct(any(), anyInt())).thenReturn(new ProductView(laptop.getId(), "LAPTOP-1", "Laptop", "Lenovo",
                "Laptops", null, null, null, Map.of(), null, 12, 2, List.of(new PriceTier(1, new BigDecimal("1000.00"))),
                new BigDecimal("1000.00"), "USD", null));

        var loaded = service.load(buyer, cart.getId());

        assertThat(loaded.items()).hasSize(1);
        assertThat(loaded.items().get(0).maxQuantity()).isEqualTo(12);
        assertThat(loaded.items().get(0).moq()).isEqualTo(2);
        assertThat(loaded.items().get(0).quantity()).isEqualTo(4);
        assertThat(loaded.unavailable()).extracting(DistributorSavedCartService.Unavailable::reason).containsExactly("item_unavailable");
        ArgumentCaptor<DistributorSavedCart> unchanged = ArgumentCaptor.forClass(DistributorSavedCart.class);
        org.mockito.Mockito.verify(carts, org.mockito.Mockito.never()).save(unchanged.capture());
    }
}
