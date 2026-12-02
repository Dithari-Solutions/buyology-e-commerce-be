package com.buyology.ecommerce.distributor.catalog;

import com.buyology.ecommerce.distributor.catalog.CatalogDtos.AdminItemUpdate;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.AdminItemView;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.CatalogFacetsView;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.PriceTier;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.ProductView;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem.PriceSource;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderStatus;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderUnitRepository;
import com.buyology.ecommerce.common.response.PageResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Prices and stock of the distributor catalog, as the server sees them: the only prices an order is
 * ever charged at.
 *
 * <p>Price: Dithari's override, else the rate on the ERPNext price list (in the buying currency only),
 * else the Item's standard_rate (when allowed). Available stock: the ERPNext stock in the distributor
 * warehouses at the last sync, minus the units of distributor orders that are not yet shipped.
 */
@Service
public class DistributorCatalogService {

    public record Price(BigDecimal amount, PriceSource source) {
        public boolean isSet() { return Money.positive(amount); }
    }

    private final DistributorCatalogItemRepository items;
    private final DistributorOrderUnitRepository units;
    private final DistributorProperties props;
    private final DistributorAudit audit;
    private final com.buyology.ecommerce.distributor.allocation.DistributorAllocationRepository allocations;

    public DistributorCatalogService(DistributorCatalogItemRepository items, DistributorOrderUnitRepository units,
                                     DistributorProperties props, DistributorAudit audit,
                                     com.buyology.ecommerce.distributor.allocation.DistributorAllocationRepository allocations) {
        this.items = items;
        this.units = units;
        this.props = props;
        this.audit = audit;
        this.allocations = allocations;
    }

    public String currency() {
        return props.getCurrency();
    }

    // ── price and stock ─────────────────────────────────────────────────────────

    public Price priceOf(DistributorCatalogItem item) {
        if (Money.positive(item.getPriceOverride())) {
            return new Price(Money.of(item.getPriceOverride()), PriceSource.OVERRIDE);
        }
        String listCurrency = item.getErpPriceCurrency();
        boolean sameCurrency = listCurrency == null || listCurrency.isBlank()
                || listCurrency.trim().equalsIgnoreCase(props.getCurrency());
        if (Money.positive(item.getErpPrice()) && sameCurrency) {
            return new Price(Money.of(item.getErpPrice()), PriceSource.PRICE_LIST);
        }
        if (props.getErp().isUseStandardRate() && Money.positive(item.getStandardRate())) {
            return new Price(Money.of(item.getStandardRate()), PriceSource.STANDARD_RATE);
        }
        return new Price(null, PriceSource.NONE);
    }

    /** Shown to distributors at all: not hidden, not disabled or removed in ERPNext, and priced. */
    public boolean isListed(DistributorCatalogItem item) {
        return !item.isHidden() && isSellable(item);
    }

    /**
     * Can be sold, in a package or on its own: present in ERPNext and priced. Hidden items still go into
     * packages; hiding only takes an item off the single-item list.
     */
    public boolean isSellable(DistributorCatalogItem item) {
        return !item.isErpDisabled() && !item.isRemovedFromErp() && priceOf(item).isSet();
    }

    /**
     * Units of each item code that are spoken for: promised to open distributor orders, or held for a distributor
     * by an active allocation (checkpoint 2). Codes with none are absent.
     */
    public Map<String, Integer> reserved(Collection<String> itemCodes) {
        Map<String, Integer> out = orderReserved(itemCodes);
        if (itemCodes == null || itemCodes.isEmpty() || allocations == null) return out;
        for (Object[] row : allocations.heldUnits(itemCodes, java.time.LocalDate.now(com.buyology.ecommerce.common.utils.BusinessZone.ID))) {
            if (row[1] != null) out.merge((String) row[0], Math.max(0, ((Number) row[1]).intValue()), Integer::sum);
        }
        return out;
    }

    /** Units of each item code promised to open distributor orders only. */
    public Map<String, Integer> orderReserved(Collection<String> itemCodes) {
        Map<String, Integer> out = new HashMap<>();
        if (itemCodes == null || itemCodes.isEmpty()) return out;
        for (Object[] row : units.reservedUnits(itemCodes, DistributorOrderStatus.RESERVING)) {
            out.put((String) row[0], row[1] == null ? 0 : ((Number) row[1]).intValue());
        }
        return out;
    }

    /**
     * Units that can still be ordered from the general stock, per item code: ERPNext stock minus open orders and
     * minus what allocations hold, never below 0.
     */
    public Map<String, Integer> available(Collection<DistributorCatalogItem> catalogItems) {
        Map<String, Integer> reserved = reserved(catalogItems.stream().map(DistributorCatalogItem::getItemCode).toList());
        Map<String, Integer> out = new HashMap<>();
        for (DistributorCatalogItem item : catalogItems) {
            out.put(item.getItemCode(), Math.max(0, item.getErpStock() - reserved.getOrDefault(item.getItemCode(), 0)));
        }
        return out;
    }

    /**
     * Units physically there for distributor orders, per item code: ERPNext stock minus open orders, allocations
     * NOT subtracted. An allocation's own order may use its units only while they are physically there.
     */
    public Map<String, Integer> physical(Collection<DistributorCatalogItem> catalogItems) {
        Map<String, Integer> reserved = orderReserved(catalogItems.stream().map(DistributorCatalogItem::getItemCode).toList());
        Map<String, Integer> out = new HashMap<>();
        for (DistributorCatalogItem item : catalogItems) {
            out.put(item.getItemCode(), Math.max(0, item.getErpStock() - reserved.getOrDefault(item.getItemCode(), 0)));
        }
        return out;
    }

    // ── distributor reads ───────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ProductView> listProducts(String search, String category, String brand, String sort, int limit) {
        List<DistributorCatalogItem> listed = items.findListed().stream().filter(this::isListed)
                .filter(i -> matches(i, search, category, brand)).toList();
        Map<String, Integer> available = available(listed);
        Comparator<ProductView> order = switch (sort == null ? "" : sort) {
            case "price-asc" -> Comparator.comparing(ProductView::unitPrice);
            case "price-desc" -> Comparator.comparing(ProductView::unitPrice).reversed();
            case "stock-desc" -> Comparator.comparingInt(ProductView::stock).reversed();
            default -> Comparator.comparing(v -> v.name().toLowerCase(Locale.ROOT));
        };
        int cap = limit <= 0 ? 500 : Math.min(limit, 1000);
        return listed.stream().map(i -> toProduct(i, available.getOrDefault(i.getItemCode(), 0)))
                .sorted(order).limit(cap).toList();
    }

    @Transactional(readOnly = true)
    public ProductView getProduct(UUID id) {
        DistributorCatalogItem item = items.findById(id).filter(this::isListed).orElseThrow(DistributorException::notFound);
        return toProduct(item, available(List.of(item)).getOrDefault(item.getItemCode(), 0));
    }

    public ProductView toProduct(DistributorCatalogItem item, int available) {
        BigDecimal price = priceOf(item).amount();
        return new ProductView(item.getId(), item.getItemCode(), item.getName(), item.getBrand(), item.getItemGroup(),
                null, item.getImageUrl(), item.getDescription(), Map.of(), null, available, item.getMinOrderQty(),
                price == null ? List.of() : List.of(new PriceTier(1, price)), price, props.getCurrency(),
                item.getStockUom());
    }

    private static boolean matches(DistributorCatalogItem item, String search, String category, String brand) {
        if (category != null && !category.isBlank() && !category.equalsIgnoreCase(nz(item.getItemGroup()))) return false;
        if (brand != null && !brand.isBlank() && !brand.equalsIgnoreCase(nz(item.getBrand()))) return false;
        if (search != null && !search.isBlank()) {
            String q = search.trim().toLowerCase(Locale.ROOT);
            return nz(item.getName()).toLowerCase(Locale.ROOT).contains(q)
                    || nz(item.getItemCode()).toLowerCase(Locale.ROOT).contains(q)
                    || nz(item.getBrand()).toLowerCase(Locale.ROOT).contains(q);
        }
        return true;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    // ── admin ────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public PageResponse<AdminItemView> adminList(String q, Boolean hidden, String itemGroup, String brand, int page,
                                                 int size) {
        PageRequest pageable = PageRequest.of(Math.max(0, page), Math.max(1, Math.min(size, 200)));
        String group = itemGroup == null || itemGroup.isBlank() ? null : itemGroup.trim().toLowerCase(Locale.ROOT);
        String brandKey = brand == null || brand.isBlank() ? null : brand.trim().toLowerCase(Locale.ROOT);
        Page<DistributorCatalogItem> result = q == null || q.isBlank()
                ? items.findForAdmin(hidden, group, brandKey, pageable)
                : items.searchForAdmin(hidden, group, brandKey, "%" + q.trim().toLowerCase(Locale.ROOT) + "%", pageable);
        Map<String, Integer> reserved = reserved(result.getContent().stream().map(DistributorCatalogItem::getItemCode).toList());
        return PageResponse.of(result, result.getContent().stream()
                .map(i -> toAdmin(i, reserved.getOrDefault(i.getItemCode(), 0))).toList());
    }

    /** The item groups and brands in the mirror, for the admin page's filters. */
    @Transactional(readOnly = true)
    public CatalogFacetsView adminFacets() {
        return new CatalogFacetsView(items.findItemGroups(), items.findBrands());
    }

    @Transactional
    public AdminItemView adminUpdate(UUID id, AdminItemUpdate update) {
        DistributorCatalogItem item = items.findById(id).orElseThrow(DistributorException::notFound);
        if (update == null) throw DistributorException.invalid("body", "Nothing to change");
        if (Boolean.TRUE.equals(update.clearPriceOverride())) {
            item.setPriceOverride(null);
        } else if (update.priceOverride() != null) {
            if (!Money.positive(update.priceOverride()) || update.priceOverride().compareTo(Money.MAX_AMOUNT) > 0
                    || !Money.hasCents(update.priceOverride())) {
                throw DistributorException.invalid("priceOverride", "The price must be above 0 with at most 2 decimals");
            }
            item.setPriceOverride(Money.of(update.priceOverride()));
        }
        if (update.hidden() != null) item.setHidden(update.hidden());
        if (update.minOrderQty() != null) {
            if (update.minOrderQty() < 1 || update.minOrderQty() > 100_000) {
                throw DistributorException.invalid("minOrderQty", "The minimum order quantity must be 1 or more");
            }
            item.setMinOrderQty(update.minOrderQty());
        }
        items.save(item);
        audit.success("DISTRIBUTOR_CATALOG_ITEM_UPDATE", DistributorAudit.CATALOG_ITEM, item.getId(),
                "hidden", item.isHidden(), "minOrderQty", item.getMinOrderQty(),
                "priceOverride", item.getPriceOverride());
        return toAdmin(item, reserved(List.of(item.getItemCode())).getOrDefault(item.getItemCode(), 0));
    }

    public AdminItemView toAdmin(DistributorCatalogItem item, int reserved) {
        Price price = priceOf(item);
        int available = Math.max(0, item.getErpStock() - reserved);
        return new AdminItemView(item.getId(), item.getItemCode(), item.getName(), item.getItemGroup(), item.getBrand(),
                item.getImageUrl(), item.getDescription(), item.getStockUom(), item.isErpDisabled(),
                item.isRemovedFromErp(), item.getErpPrice(), item.getErpPriceCurrency(), item.getStandardRate(),
                item.getPriceOverride(), price.amount(), price.source().name().toLowerCase(Locale.ROOT),
                item.getErpStock(), reserved, available, item.isHidden(), item.getMinOrderQty(), item.getSyncedAt(),
                isListed(item) && available >= item.getMinOrderQty());
    }
}
