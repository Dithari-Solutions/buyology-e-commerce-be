package com.buyology.ecommerce.product.repository;

import com.buyology.ecommerce.product.domain.ProductVariant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface ProductVariantRepository extends JpaRepository<ProductVariant, UUID> {

    List<ProductVariant> findByProductId(UUID productId);

    List<ProductVariant> findByProductIdIn(List<UUID> productIds);

    /** The variant whose SKU is this ERPNext item code, if any (SKUs are unique). Used by the distributor stock push. */
    java.util.Optional<ProductVariant> findBySku(String sku);

    /**
     * Variants whose SKU equals {@code sku} ignoring case, with their product loaded — trashed
     * products' variants included, since the variant SKU unique constraint still covers them.
     */
    @Query("SELECT v FROM ProductVariant v JOIN FETCH v.product WHERE LOWER(v.sku) = LOWER(:sku)")
    List<ProductVariant> findAllBySkuIgnoreCaseWithProduct(@Param("sku") String sku);
}
