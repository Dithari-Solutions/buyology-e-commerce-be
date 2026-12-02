package com.buyology.ecommerce.distributor.packages;

import com.buyology.ecommerce.common.utils.CountryCodeUtil;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * When a package may be bought, in one place so the catalog, the quote and the order agree:
 * published, inside its window, offered to this company (by company or by country; both lists empty =
 * everyone), every line's item still sellable, the ERPNext stock covering its lines, and the company
 * under its per-distributor maximum.
 */
public final class PackageRules {

    public enum Reason {
        NOT_PUBLISHED, NOT_STARTED, ENDED, NOT_OFFERED, ITEM_UNAVAILABLE, OUT_OF_STOCK, LIMIT_REACHED;

        public String api() { return name().toLowerCase(); }
    }

    /**
     * @param offered     the company may see it at all
     * @param stock       packages the current stock covers
     * @param remaining   packages the company may still buy under the maximum; null = no maximum
     * @param reason      why it cannot be bought now; null when it can
     */
    public record Availability(boolean offered, int stock, Integer remaining, Reason reason) {
        public boolean buyable() { return reason == null; }

        /** The most this company can order right now. */
        public int maxOrderable() {
            if (!buyable()) return 0;
            return remaining == null ? stock : Math.min(stock, remaining);
        }
    }

    private PackageRules() {
    }

    /** Published, inside the window and eligible: shown in the distributor's catalog. */
    public static Reason offerProblem(DistributorPackage pkg, UUID companyId, String countryCode, Instant now) {
        if (pkg.getStatus() != DistributorPackage.Status.PUBLISHED) return Reason.NOT_PUBLISHED;
        if (pkg.getAvailableFrom() != null && now.isBefore(pkg.getAvailableFrom())) return Reason.NOT_STARTED;
        if (pkg.getAvailableUntil() != null && !now.isBefore(pkg.getAvailableUntil())) return Reason.ENDED;
        if (!eligible(pkg, companyId, countryCode)) return Reason.NOT_OFFERED;
        return null;
    }

    public static boolean eligible(DistributorPackage pkg, UUID companyId, String countryCode) {
        boolean noCompanies = pkg.getCompanyIds() == null || pkg.getCompanyIds().isEmpty();
        boolean noCountries = pkg.getCountryCodes() == null || pkg.getCountryCodes().isEmpty();
        if (noCompanies && noCountries) return true;
        if (!noCompanies && companyId != null && pkg.getCompanyIds().contains(companyId)) return true;
        return !noCountries && countryCode != null
                && pkg.getCountryCodes().stream().anyMatch(code -> CountryCodeUtil.isSameCountry(code, countryCode));
    }

    /**
     * Packages the stock covers: the smallest, over its lines, of available units divided by the units one
     * package needs. 0 when a line's item is missing or cannot be sold.
     */
    public static int stock(List<DistributorPackageLine> lines, Map<String, DistributorCatalogItem> itemsByCode,
                            Map<String, Integer> availableByCode, Predicate<DistributorCatalogItem> sellable) {
        if (lines == null || lines.isEmpty()) return 0;
        int stock = Integer.MAX_VALUE;
        for (DistributorPackageLine line : lines) {
            DistributorCatalogItem item = itemsByCode.get(line.getItemCode());
            if (item == null || !sellable.test(item) || line.getQuantity() <= 0) return 0;
            int available = availableByCode.getOrDefault(line.getItemCode(), 0);
            stock = Math.min(stock, available / line.getQuantity());
        }
        return stock == Integer.MAX_VALUE ? 0 : stock;
    }

    public static Availability evaluate(DistributorPackage pkg, List<DistributorPackageLine> lines,
                                        Map<String, DistributorCatalogItem> itemsByCode,
                                        Map<String, Integer> availableByCode,
                                        Predicate<DistributorCatalogItem> sellable,
                                        UUID companyId, String countryCode, long orderedByCompany, Instant now) {
        Reason offer = offerProblem(pkg, companyId, countryCode, now);
        int stock = stock(lines, itemsByCode, availableByCode, sellable);
        Integer remaining = pkg.getMaxPerDistributor() == null ? null
                : (int) Math.max(0, pkg.getMaxPerDistributor() - orderedByCompany);
        if (offer != null) return new Availability(false, stock, remaining, offer);
        boolean itemMissing = lines == null || lines.isEmpty() || lines.stream().anyMatch(line -> {
            DistributorCatalogItem item = itemsByCode.get(line.getItemCode());
            return item == null || !sellable.test(item);
        });
        if (itemMissing) return new Availability(true, 0, remaining, Reason.ITEM_UNAVAILABLE);
        if (remaining != null && remaining <= 0) return new Availability(true, stock, remaining, Reason.LIMIT_REACHED);
        if (stock <= 0) return new Availability(true, 0, remaining, Reason.OUT_OF_STOCK);
        return new Availability(true, stock, remaining, null);
    }
}
