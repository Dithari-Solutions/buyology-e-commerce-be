package com.buyology.ecommerce.product.repository;

import com.buyology.ecommerce.product.domain.ProductVariantOption;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ProductVariantOptionRepository extends JpaRepository<ProductVariantOption, UUID> {

    List<ProductVariantOption> findByVariantId(UUID variantId);

    /** Every variant link to any of these product spec options (used when merging spec options). */
    List<ProductVariantOption> findByOption_IdIn(java.util.Collection<UUID> optionIds);

    List<ProductVariantOption> findByVariantIdIn(List<UUID> variantIds);
}
