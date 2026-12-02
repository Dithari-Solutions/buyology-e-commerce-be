package com.buyology.ecommerce.distributor.packages;

import com.buyology.ecommerce.distributor.catalog.CatalogDtos.ProductView;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** JSON shapes of the package endpoints. The distributor view follows the dashboard's PackageDetails. */
public final class PackageDtos {

    private PackageDtos() {
    }

    public record PackageItemView(UUID productId, String sku, String name, int quantity) {}

    public record PackageContentLine(ProductView product, int quantity, BigDecimal separateUnitPrice,
                                     BigDecimal separateTotal) {}

    /** What a distributor sees: the dashboard's {@code PackageDetails} plus availability fields. */
    public record PackageDetails(
            UUID id,
            String sku,
            String name,
            String summary,
            String image,
            List<PackageItemView> items,
            BigDecimal price,
            String currency,
            int stock,
            Integer warrantyMonths,
            boolean featured,
            List<PackageContentLine> contents,
            int totalUnits,
            int deviceUnits,
            BigDecimal pricePerDevice,
            BigDecimal separatePrice,
            BigDecimal savings,
            BigDecimal savingsRate,
            Instant availableFrom,
            Instant availableUntil,
            Integer maxPerDistributor,
            int orderedByYou,
            Integer remainingForYou,
            boolean buyable,
            String unavailableReason) {}

    public record PackageLineInput(String itemCode, Integer quantity) {}

    public record PackageInput(
            String code,
            String name,
            String description,
            String imageUrl,
            List<PackageLineInput> lines,
            BigDecimal price,
            Instant availableFrom,
            Instant availableUntil,
            Integer maxPerDistributor,
            Boolean featured,
            Integer warrantyMonths,
            List<UUID> companyIds,
            List<String> countryCodes,
            String status) {
        /** Without a status: create makes a draft, update keeps the status (checkpoint 1's shape). */
        public PackageInput(String code, String name, String description, String imageUrl, List<PackageLineInput> lines,
                            BigDecimal price, Instant availableFrom, Instant availableUntil, Integer maxPerDistributor,
                            Boolean featured, Integer warrantyMonths, List<UUID> companyIds, List<String> countryCodes) {
            this(code, name, description, imageUrl, lines, price, availableFrom, availableUntil, maxPerDistributor, featured,
                    warrantyMonths, companyIds, countryCodes, null);
        }
    }

    public record PackageStatusInput(String status) {}

    /** A copy of a package: optional new code and name (defaults: a new PKG- code, "name (copy)"). */
    public record DuplicateInput(String code, String name) {}

    public record AdminPackageLineView(String itemCode, int quantity, String name, int available, UUID catalogItemId) {}

    public record AdminPackageView(
            UUID id,
            String code,
            String name,
            String description,
            String image,
            String imageUrl,
            List<AdminPackageLineView> lines,
            BigDecimal price,
            String currency,
            String status,
            Instant availableFrom,
            Instant availableUntil,
            Integer maxPerDistributor,
            boolean featured,
            Integer warrantyMonths,
            List<UUID> companyIds,
            List<String> countryCodes,
            int stock,
            long orderedCount,
            Instant createdAt,
            Instant updatedAt) {}
}
