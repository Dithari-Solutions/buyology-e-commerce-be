package com.buyology.ecommerce.product.service;

import com.buyology.ecommerce.infrastructure.external.ContaboObjectService;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.domain.ProductMedia;
import com.buyology.ecommerce.product.domain.ProductVariant;
import com.buyology.ecommerce.product.dto.SkuLookupResult;
import com.buyology.ecommerce.product.repository.ProductMediaRepository;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductTranslationRepository;
import com.buyology.ecommerce.product.repository.ProductVariantRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Answers "is this SKU already taken?" for the admin product form, as the admin types.
 *
 * <p>Product SKUs and variant SKUs are checked together, because to a person they are the same thing
 * (an item code), even though the database keeps them in two tables with two separate unique
 * constraints. Trashed products are included: soft delete leaves the SKU on the row, and both unique
 * constraints cover deleted rows, so a SKU held by a product in Trash still cannot be reused.
 */
@Service
public class ProductSkuLookupService {

    private final ProductRepository productRepository;
    private final ProductVariantRepository variantRepository;
    private final ProductTranslationRepository translationRepository;
    private final ProductMediaRepository mediaRepository;
    private final ContaboObjectService contaboObjectService;

    public ProductSkuLookupService(ProductRepository productRepository,
                                   ProductVariantRepository variantRepository,
                                   ProductTranslationRepository translationRepository,
                                   ProductMediaRepository mediaRepository,
                                   ContaboObjectService contaboObjectService) {
        this.productRepository = productRepository;
        this.variantRepository = variantRepository;
        this.translationRepository = translationRepository;
        this.mediaRepository = mediaRepository;
        this.contaboObjectService = contaboObjectService;
    }

    /**
     * Products and variants whose SKU equals {@code sku} (trimmed, ignoring case), in any status.
     *
     * @param lang             language for the title
     * @param excludeProductId the product being edited: it and its own variants are not reported
     * @return product matches first, then variant matches; empty for a blank SKU
     */
    @Transactional(readOnly = true)
    public List<SkuLookupResult> lookup(String sku, String lang, UUID excludeProductId) {
        if (sku == null || sku.isBlank()) {
            return List.of();
        }
        String needle = sku.trim();

        List<Product> products = productRepository.findAllBySkuIgnoreCase(needle).stream()
                .filter(p -> !p.getId().equals(excludeProductId))
                .toList();
        List<ProductVariant> variants = variantRepository.findAllBySkuIgnoreCaseWithProduct(needle).stream()
                .filter(v -> v.getProduct() != null && !v.getProduct().getId().equals(excludeProductId))
                .toList();
        if (products.isEmpty() && variants.isEmpty()) {
            return List.of();
        }

        Set<UUID> productIds = new LinkedHashSet<>();
        products.forEach(p -> productIds.add(p.getId()));
        variants.forEach(v -> productIds.add(v.getProduct().getId()));
        List<UUID> ids = new ArrayList<>(productIds);

        Map<UUID, String> titles = titlesIn(ids, lang);
        Map<UUID, String> thumbnails = thumbnails(ids);

        List<SkuLookupResult> results = new ArrayList<>();
        for (Product p : products) {
            results.add(new SkuLookupResult(p.getId(), p.getSku(), null, null,
                    titles.get(p.getId()), p.getStatus(), thumbnails.get(p.getId())));
        }
        for (ProductVariant v : variants) {
            Product p = v.getProduct();
            results.add(new SkuLookupResult(p.getId(), p.getSku(), v.getId(), v.getSku(),
                    titles.get(p.getId()), p.getStatus(), thumbnails.get(p.getId())));
        }
        return results;
    }

    private Map<UUID, String> titlesIn(List<UUID> productIds, String lang) {
        String language = (lang == null || lang.isBlank()) ? "EN" : lang.trim();
        Map<UUID, String> titles = new HashMap<>();
        for (Object[] row : translationRepository.findTitleRowsByProductIds(productIds)) {
            if (row[0] instanceof UUID productId && row[1] instanceof String rowLang
                    && language.equalsIgnoreCase(rowLang)) {
                titles.putIfAbsent(productId, (String) row[2]);
            }
        }
        return titles;
    }

    private Map<UUID, String> thumbnails(List<UUID> productIds) {
        Map<UUID, List<ProductMedia>> mediaByProduct = mediaRepository.findByProductIdIn(productIds).stream()
                .filter(m -> m.getProduct() != null)
                .collect(Collectors.groupingBy(m -> m.getProduct().getId()));
        Map<UUID, String> thumbnails = new HashMap<>();
        mediaByProduct.forEach((productId, media) -> {
            ProductMedia first = firstImage(media);
            if (first != null) {
                // Signed exactly as the product list signs its media URLs.
                thumbnails.put(productId, contaboObjectService.getPresignedUrl(first.getUrl()));
            }
        });
        return thumbnails;
    }

    /**
     * The image a list row would lead with: a product-level image before a colour's image, the primary
     * one first, then by position and age. Videos are never a thumbnail.
     */
    static ProductMedia firstImage(List<ProductMedia> media) {
        return media.stream()
                .filter(Objects::nonNull)
                .filter(m -> m.getMediaType() == ProductMedia.MediaType.IMAGE)
                .filter(m -> m.getUrl() != null && !m.getUrl().isBlank())
                .min(Comparator
                        .comparing((ProductMedia m) -> m.getColorOption() != null)
                        .thenComparing(m -> !Boolean.TRUE.equals(m.getIsPrimary()))
                        .thenComparing(m -> m.getOrderIndex() == null ? Integer.MAX_VALUE : m.getOrderIndex())
                        .thenComparing(m -> m.getCreatedAt() == null ? Instant.MAX : m.getCreatedAt()))
                .orElse(null);
    }
}
