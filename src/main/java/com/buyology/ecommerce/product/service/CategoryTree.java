package com.buyology.ecommerce.product.service;

import com.buyology.ecommerce.product.domain.ProductCategory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Walks the product category tree (categories point at their parent). */
public final class CategoryTree {

    private CategoryTree() {
    }

    /**
     * The category itself and every category below it, at any depth.
     *
     * <p>Walked in memory over the whole table: the category list is tens of rows, and a product sits
     * on its deepest category, so a filter on "Computers" has to reach "Computers &gt; Laptops &gt;
     * Gaming". A cycle in the parent links (which the data model does not forbid) cannot loop forever,
     * because a category is only visited once.
     *
     * @param rootId the category to start from; always part of the result
     * @param all    every category
     */
    public static Set<UUID> selfAndDescendants(UUID rootId, Collection<ProductCategory> all) {
        Map<UUID, List<UUID>> childrenByParent = new HashMap<>();
        for (ProductCategory category : all) {
            if (category.getParent() != null && category.getId() != null) {
                childrenByParent.computeIfAbsent(category.getParent().getId(), k -> new ArrayList<>())
                        .add(category.getId());
            }
        }
        Set<UUID> result = new LinkedHashSet<>();
        result.add(rootId);
        Deque<UUID> queue = new ArrayDeque<>();
        queue.add(rootId);
        while (!queue.isEmpty()) {
            for (UUID child : childrenByParent.getOrDefault(queue.poll(), List.of())) {
                if (result.add(child)) {
                    queue.add(child);
                }
            }
        }
        return result;
    }
}
