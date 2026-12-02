package com.buyology.ecommerce.distributor.programme;

import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogService;
import com.buyology.ecommerce.distributor.common.Money;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Catalogue facts the network area works with (the dashboard's {@code resellers/config.ts} SkuFacts): a SKU is an
 * ERPNext item in the distributor catalog mirror, matched ignoring case; its category is the ERPNext item group;
 * its list price to resellers is the distributor's own catalog unit price (0 when it has none).
 */
@Component
public class SkuDirectory {

    static final int EDITOR_LIMIT = 2000;

    public record SkuFacts(String sku, String name, String category, BigDecimal listPrice) {}

    private final ProgrammeCatalogQueries catalogQueries;
    private final DistributorCatalogItemRepository items;
    private final DistributorCatalogService catalog;
    private final ProgrammeOrderQueries orders;

    public SkuDirectory(ProgrammeCatalogQueries catalogQueries, DistributorCatalogItemRepository items,
                        DistributorCatalogService catalog, ProgrammeOrderQueries orders) {
        this.catalogQueries = catalogQueries;
        this.items = items;
        this.catalog = catalog;
        this.orders = orders;
    }

    /** Facts for these SKUs, keyed by lower-case SKU; unknown SKUs are absent. */
    @Transactional(readOnly = true)
    public Map<String, SkuFacts> lookup(Collection<String> skus) {
        Set<String> lower = new HashSet<>();
        for (String sku : skus) {
            if (sku != null && !sku.isBlank()) lower.add(sku.trim().toLowerCase(Locale.ROOT));
        }
        Map<String, SkuFacts> out = new HashMap<>();
        if (lower.isEmpty()) return out;
        List<String> batch = new ArrayList<>(lower);
        for (int i = 0; i < batch.size(); i += 500) {
            for (DistributorCatalogItem item : catalogQueries.findByLowerCodes(batch.subList(i, Math.min(i + 500, batch.size())))) {
                out.put(item.getItemCode().toLowerCase(Locale.ROOT), facts(item));
            }
        }
        return out;
    }

    /** The sell-out editor's SKU list: what the company ordered plus every listed item, by SKU, at most 2000. */
    @Transactional(readOnly = true)
    public List<SkuFacts> editorList(UUID companyId) {
        Map<String, SkuFacts> bySku = new LinkedHashMap<>();
        List<String> bought = orders.itemCodes(companyId, ProgrammePurchases.COUNTED);
        if (!bought.isEmpty()) {
            for (DistributorCatalogItem item : items.findByItemCodeIn(bought)) bySku.put(item.getItemCode(), facts(item));
        }
        for (DistributorCatalogItem item : items.findListed()) {
            if (bySku.size() >= EDITOR_LIMIT) break;
            bySku.putIfAbsent(item.getItemCode(), facts(item));
        }
        List<SkuFacts> out = new ArrayList<>(bySku.values());
        out.sort(Comparator.comparing(SkuFacts::sku, String.CASE_INSENSITIVE_ORDER));
        return out.size() > EDITOR_LIMIT ? out.subList(0, EDITOR_LIMIT) : out;
    }

    private SkuFacts facts(DistributorCatalogItem item) {
        DistributorCatalogService.Price price = catalog.priceOf(item);
        return new SkuFacts(item.getItemCode(), item.getName(), blankToNull(item.getItemGroup()),
                price.isSet() ? price.amount() : Money.ZERO);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
