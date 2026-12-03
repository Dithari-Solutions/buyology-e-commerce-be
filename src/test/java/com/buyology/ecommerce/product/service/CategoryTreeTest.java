package com.buyology.ecommerce.product.service;

import com.buyology.ecommerce.product.domain.ProductCategory;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CategoryTreeTest {

    private static ProductCategory category(ProductCategory parent) {
        ProductCategory c = new ProductCategory();
        ReflectionTestUtils.setField(c, "id", UUID.randomUUID());
        c.setParent(parent);
        return c;
    }

    @Test
    void aCategoryReachesEveryLevelBelowItAndNothingBesideIt() {
        ProductCategory computers = category(null);
        ProductCategory laptops = category(computers);
        ProductCategory gaming = category(laptops);
        ProductCategory desktops = category(computers);
        ProductCategory audio = category(null);
        ProductCategory headphones = category(audio);

        Set<UUID> ids = CategoryTree.selfAndDescendants(computers.getId(),
                List.of(headphones, gaming, audio, desktops, laptops, computers));

        assertEquals(Set.of(computers.getId(), laptops.getId(), gaming.getId(), desktops.getId()), ids);
    }

    @Test
    void aLeafIsJustItself() {
        ProductCategory computers = category(null);
        ProductCategory laptops = category(computers);

        assertEquals(Set.of(laptops.getId()),
                CategoryTree.selfAndDescendants(laptops.getId(), List.of(computers, laptops)));
    }

    @Test
    void aCycleInTheParentLinksDoesNotLoopForever() {
        ProductCategory a = category(null);
        ProductCategory b = category(a);
        a.setParent(b);

        assertEquals(Set.of(a.getId(), b.getId()), CategoryTree.selfAndDescendants(a.getId(), List.of(a, b)));
    }
}
