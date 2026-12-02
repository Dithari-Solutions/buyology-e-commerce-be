package com.buyology.ecommerce.distributor.store;

import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver;
import com.buyology.ecommerce.distributor.company.service.CompanyContextResolver.CompanyContext;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.store.domain.StoreProductVariant;
import com.buyology.ecommerce.store.dto.UpdateStoreProductRequest;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.store.repository.StoreProductVariantRepository;
import com.buyology.ecommerce.store.service.StoreProductService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * "My store": the region store's listings that came from this distributor's deliveries, with the store's
 * own units of each (V84: deliveries add, retail checkout takes, cancellations and returns give back), and
 * the two things a distributor may change there: the retail price and whether the listing is on sale.
 * Changes go through StoreProductService, so the storefront's own rules (a consumer listing needs a price
 * above zero, reactivating clears a removed listing) apply unchanged.
 */
@Service
public class DistributorStoreService {

    public record StoreView(UUID id, String name, String slug, String countryCode, String currency, String status) {}

    public record StoreListing(UUID id, UUID productId, String sku, String name, String image, BigDecimal retailPrice,
                               String currency, boolean active, int stock, int unitsReceived, int unitsSold,
                               int unitsReserved, Instant lastDeliveredAt, List<VariantStock> variants) {}

    /** One variant's row in the store: its own per-store count. */
    public record VariantStock(UUID id, UUID variantId, String sku, int stock, boolean active) {}

    /** What the store's retail orders did with a product's own units. */
    record RetailUnits(int sold, int reserved) {}

    public record ListingUpdate(BigDecimal retailPrice, Boolean active) {}

    private final CompanyContextResolver contexts;
    private final DistributorStoreStockRepository stock;
    private final StoreProductRepository storeProducts;
    private final StoreProductVariantRepository storeVariants;
    private final StoreProductService storeProductService;
    private final DistributorAudit audit;

    public DistributorStoreService(CompanyContextResolver contexts, DistributorStoreStockRepository stock,
                                   StoreProductRepository storeProducts, StoreProductVariantRepository storeVariants,
                                   StoreProductService storeProductService, DistributorAudit audit) {
        this.contexts = contexts;
        this.stock = stock;
        this.storeProducts = storeProducts;
        this.storeVariants = storeVariants;
        this.storeProductService = storeProductService;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public StoreView store(UUID companyId) {
        CompanyContext context = contexts.of(companyId);
        Store store = context.store();
        if (store == null) return null;
        return new StoreView(store.getId(), store.getName(), store.getSlug(), context.countryCode(), currencyOf(context),
                store.getStatus() == null ? null : store.getStatus().name().toLowerCase());
    }

    @Transactional(readOnly = true)
    public List<StoreListing> listings(UUID companyId) {
        CompanyContext context = contexts.of(companyId);
        if (context.store() == null) {
            throw DistributorException.conflict("store_not_configured", "Your company is not linked to a regional store yet");
        }
        List<DistributorStoreStock> rows = stock.findByCompanyIdOrderByNameAsc(companyId).stream()
                .filter(row -> row.getStoreId().equals(context.store().getId())).toList();
        if (rows.isEmpty()) return List.of();
        List<UUID> listingIds = rows.stream().map(DistributorStoreStock::getStoreProductId).toList();
        Map<UUID, StoreProduct> listings = storeProducts.findAllById(listingIds)
                .stream().collect(Collectors.toMap(StoreProduct::getId, Function.identity()));
        Map<UUID, Integer> onHand = onHand(listingIds);
        Map<UUID, List<VariantStock>> variants = variants(listingIds);
        Map<UUID, RetailUnits> retail = retailUnits(context.store().getId(), rows);
        String currency = currencyOf(context);
        return rows.stream().map(row -> view(row, listings.get(row.getStoreProductId()), onHand, variants, retail, currency))
                .toList();
    }

    @Transactional
    public StoreListing update(UUID companyId, UUID storeProductId, ListingUpdate update) {
        CompanyContext context = contexts.of(companyId);
        if (context.store() == null) {
            throw DistributorException.conflict("store_not_configured", "Your company is not linked to a regional store yet");
        }
        // Only a listing this company stocks: another listing's id answers "not found".
        DistributorStoreStock row = stock.findByStoreProductIdAndCompanyId(storeProductId, companyId)
                .filter(r -> r.getStoreId().equals(context.store().getId()))
                .orElseThrow(DistributorException::notFound);
        if (update == null || (update.retailPrice() == null && update.active() == null)) {
            throw DistributorException.invalid("body", "Send retailPrice and/or active");
        }
        StoreProduct listing = storeProducts.findById(storeProductId).orElseThrow(DistributorException::notFound);
        BigDecimal price = update.retailPrice();
        if (price != null && (!Money.positive(price) || price.compareTo(Money.MAX_AMOUNT) > 0 || !Money.hasCents(price))) {
            throw DistributorException.invalid("retailPrice", "The retail price must be above 0 with at most 2 decimals");
        }
        BigDecimal effectivePrice = price != null ? price : listing.getStorePrice();
        if (Boolean.TRUE.equals(update.active()) && !Money.positive(effectivePrice)) {
            throw DistributorException.conflict("price_required", "Set a retail price before switching the product on");
        }

        UpdateStoreProductRequest request = new UpdateStoreProductRequest();
        if (price != null) request.setStorePrice(Money.of(price));
        if (update.active() != null) {
            request.setIsActive(update.active());
            // The consumer channel follows the switch: on sale means sold on the storefront.
            request.setB2cEnabled(update.active());
        }
        try {
            storeProductService.updateStoreProduct(context.store().getId(), storeProductId, request);
        } catch (IllegalArgumentException e) {
            throw DistributorException.badRequest("invalid_input", e.getMessage());
        }
        audit.success("DISTRIBUTOR_STORE_LISTING_UPDATE", DistributorAudit.STORE_LISTING, storeProductId,
                "price", price, "active", update.active());
        StoreProduct saved = storeProducts.findById(storeProductId).orElseThrow(DistributorException::notFound);
        List<UUID> ids = List.of(storeProductId);
        return view(row, saved, onHand(ids), variants(ids), retailUnits(context.store().getId(), List.of(row)),
                currencyOf(context));
    }

    /** The listings' own counts, read from the rows (never a loaded entity's possibly stale copy). */
    private Map<UUID, Integer> onHand(List<UUID> listingIds) {
        Map<UUID, Integer> out = new HashMap<>();
        if (listingIds.isEmpty()) return out;
        for (Object[] result : storeProducts.findStockOnHandByIds(listingIds)) {
            if (result[1] != null) out.put(uuid(result[0]), ((Number) result[1]).intValue());
        }
        return out;
    }

    private Map<UUID, List<VariantStock>> variants(List<UUID> listingIds) {
        if (listingIds.isEmpty()) return Map.of();
        return storeVariants.findWithVariantByStoreProductIds(listingIds).stream()
                .collect(Collectors.groupingBy(v -> v.getStoreProduct().getId(),
                        Collectors.mapping(DistributorStoreService::variantView, Collectors.toList())));
    }

    private static VariantStock variantView(StoreProductVariant v) {
        return new VariantStock(v.getId(), v.getVariant().getId(), v.getVariant().getSku(),
                v.getStock() == null ? 0 : Math.max(0, v.getStock()), Boolean.TRUE.equals(v.getIsActive()));
    }

    private Map<UUID, RetailUnits> retailUnits(UUID storeId, List<DistributorStoreStock> rows) {
        Map<UUID, RetailUnits> out = new HashMap<>();
        List<UUID> productIds = rows.stream().map(DistributorStoreStock::getProductId).distinct().toList();
        if (productIds.isEmpty()) return out;
        for (Object[] result : stock.retailUnitsByProduct(storeId, productIds)) {
            out.put(uuid(result[0]), new RetailUnits(result[1] == null ? 0 : ((Number) result[1]).intValue(),
                    result[2] == null ? 0 : ((Number) result[2]).intValue()));
        }
        return out;
    }

    private static StoreListing view(DistributorStoreStock row, StoreProduct listing, Map<UUID, Integer> onHand,
                                     Map<UUID, List<VariantStock>> variants, Map<UUID, RetailUnits> retail,
                                     String currency) {
        RetailUnits units = retail.getOrDefault(row.getProductId(), new RetailUnits(0, 0));
        BigDecimal price = listing == null || !Money.positive(listing.getStorePrice()) ? null : Money.of(listing.getStorePrice());
        boolean active = listing != null && Boolean.TRUE.equals(listing.getIsActive()) && listing.getDeletedAt() == null;
        List<VariantStock> variantRows = variants.getOrDefault(row.getStoreProductId(), List.of());
        int stockNow = Math.max(0, onHand.getOrDefault(row.getStoreProductId(), 0))
                + variantRows.stream().mapToInt(VariantStock::stock).sum();
        return new StoreListing(row.getStoreProductId(), row.getProductId(), row.getItemCode(), row.getName(),
                row.getImageUrl(), price, currency, active, stockNow, row.getUnitsReceived(), units.sold(),
                units.reserved(), row.getLastReceivedAt(), variantRows);
    }

    private static UUID uuid(Object value) {
        return value instanceof UUID id ? id : UUID.fromString(String.valueOf(value));
    }

    private static String currencyOf(CompanyContext context) {
        return context.country() == null ? null : context.country().getCurrency();
    }
}
