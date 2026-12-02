package com.buyology.ecommerce.product.repository;

import com.buyology.ecommerce.product.domain.ProductVariant;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ProductVariantRepository extends JpaRepository<ProductVariant, UUID> {

    List<ProductVariant> findByProductId(UUID productId);

    List<ProductVariant> findByProductIdIn(List<UUID> productIds);

    /** The variant whose SKU is this ERPNext item code, if any (SKUs are unique). Used by the distributor stock push. */
    java.util.Optional<ProductVariant> findBySku(String sku);
}
