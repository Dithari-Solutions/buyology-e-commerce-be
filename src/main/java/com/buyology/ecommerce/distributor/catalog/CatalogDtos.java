package com.buyology.ecommerce.distributor.catalog;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** JSON shapes of the catalog endpoints. Field names follow the distributor dashboard's catalog types. */
public final class CatalogDtos {

    private CatalogDtos() {
    }

    public record PriceTier(int minQty, BigDecimal unitPrice) {}

    /** The dashboard's {@code Product}, from the ERPNext mirror. */
    public record ProductView(
            UUID id,
            String sku,
            String name,
            String brand,
            String category,
            String grade,
            String image,
            String summary,
            Map<String, String> specs,
            Integer warrantyMonths,
            int stock,
            int moq,
            List<PriceTier> priceTiers,
            BigDecimal unitPrice,
            String currency,
            String uom) {}

    public record AdminItemView(
            UUID id,
            String itemCode,
            String name,
            String itemGroup,
            String brand,
            String image,
            String description,
            String uom,
            boolean erpDisabled,
            boolean removedFromErp,
            BigDecimal erpPrice,
            String erpPriceCurrency,
            BigDecimal standardRate,
            BigDecimal priceOverride,
            BigDecimal price,
            String priceSource,
            int erpStock,
            int reserved,
            int available,
            boolean hidden,
            int minOrderQty,
            Instant syncedAt,
            boolean buyable) {}

    /** Admin controls on one item. A null field is left unchanged. */
    public record CatalogFacetsView(List<String> itemGroups, List<String> brands) {}

    public record AdminItemUpdate(
            BigDecimal priceOverride,
            Boolean clearPriceOverride,
            Boolean hidden,
            Integer minOrderQty) {}

    public record SyncRunView(
            UUID id,
            String trigger,
            String status,
            Instant startedAt,
            Instant finishedAt,
            int itemsSeen,
            int itemsCreated,
            int itemsUpdated,
            int itemsRemoved,
            String error) {

        public static SyncRunView of(DistributorCatalogSync run) {
            if (run == null) return null;
            return new SyncRunView(run.getId(), run.getTrigger().name().toLowerCase(),
                    run.getStatus().name().toLowerCase(), run.getStartedAt(), run.getFinishedAt(),
                    run.getItemsSeen(), run.getItemsCreated(), run.getItemsUpdated(), run.getItemsRemoved(),
                    run.getError());
        }
    }

    public record CatalogConfigView(
            boolean erpEnabled,
            boolean scheduledSync,
            long intervalMinutes,
            String priceList,
            List<String> warehouses,
            boolean standardRateFallback,
            String currency,
            SyncRunView lastRun) {}
}
