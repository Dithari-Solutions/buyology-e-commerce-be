package com.buyology.ecommerce.product.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

/**
 * One product or variant already using a SKU — the admin form's live "item code already exists" warning.
 *
 * <p>A product's own SKU matching gives {@code variantId = variantSku = null}; a variant's SKU
 * matching gives the variant and its product.
 */
@Schema(description = "A product or variant that already uses the looked-up SKU")
public record SkuLookupResult(
        UUID productId,
        String productSku,
        UUID variantId,
        String variantSku,
        @Schema(description = "Product title in the requested language, null when it has none")
        String title,
        @Schema(description = "Product status: ACTIVE, INACTIVE, DELETED (in Trash), ...")
        String status,
        @Schema(description = "Signed URL of the product's first image, null when it has none")
        String thumbnailUrl) {
}
