package com.buyology.ecommerce.distributor.order.service;

import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogService;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.common.Money;
import com.buyology.ecommerce.distributor.config.DistributorProperties;
import com.buyology.ecommerce.distributor.order.OrderDtos.CheckoutLineInput;
import com.buyology.ecommerce.distributor.order.domain.DeliveryOption;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine.Kind;
import com.buyology.ecommerce.distributor.packages.DistributorPackage;
import com.buyology.ecommerce.distributor.packages.DistributorPackageLine;
import com.buyology.ecommerce.distributor.packages.DistributorPackageRepository;
import com.buyology.ecommerce.distributor.packages.DistributorPackageService;
import com.buyology.ecommerce.distributor.packages.PackageRules;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Prices a cart the way the server will charge it: catalog prices and package prices from the database,
 * delivery from the settings, VAT on goods and delivery. Nothing a client sends about money is read.
 *
 * <p>It also checks what would stop the order (an item or package that cannot be bought, the minimum
 * order quantity, a package's per-distributor maximum, and the stock, counted per ERPNext item with
 * packages opened up, so one order cannot oversell an item by asking for it twice) and returns those as
 * problems. The quote shows them; placing an order refuses on the first one.
 */
@Service
public class DistributorPricingService {

    public static final int MAX_LINES = 100;
    public static final int MAX_QUANTITY = 100_000;

    /**
     * One priced line. {@code contents} lists what one package holds. A line drawn from an allocation carries
     * the allocation (its key is {@code allocation:AL-…}); a line priced by an accepted quote carries the quote.
     */
    public record PricedLine(Kind kind, UUID itemId, String sku, String name, String image, String brand,
                             String category, int unitsPerItem, int quantity, BigDecimal listUnitPrice,
                             BigDecimal unitPrice, BigDecimal lineTotal, List<Content> contents,
                             UUID allocationId, String allocationNumber, UUID quoteId, String quoteNumber) {
        public PricedLine(Kind kind, UUID itemId, String sku, String name, String image, String brand,
                          String category, int unitsPerItem, int quantity, BigDecimal listUnitPrice,
                          BigDecimal unitPrice, BigDecimal lineTotal, List<Content> contents) {
            this(kind, itemId, sku, name, image, brand, category, unitsPerItem, quantity, listUnitPrice, unitPrice,
                    lineTotal, contents, null, null, null, null);
        }

        public String key() {
            return allocationNumber != null ? "allocation:" + allocationNumber : kind.api() + ":" + itemId;
        }
    }

    /**
     * Prices agreed in an accepted quote: unit prices by {@code product:<id>} / {@code package:<id>}. A quoted line
     * waives the minimum order quantity (Dithari agreed to the quantity); stock and package limits still apply.
     */
    public record QuoteTerms(UUID quoteId, String quoteNumber, Map<String, BigDecimal> unitPrices) {}

    public record Content(String sku, String name, int quantity) {}

    /** Units of one ERPNext item across the whole cart, with its net rate per unit for ERPNext. */
    public record UnitLine(String itemCode, String itemName, int units, BigDecimal rate) {}

    public record Totals(BigDecimal subtotal, BigDecimal shipping, BigDecimal vatRatePercent, BigDecimal vat,
                         BigDecimal total) {}

    public record Problem(HttpStatus status, String code, String message, Map<String, Object> details) {
        public DistributorException toException() {
            DistributorException e = new DistributorException(status, code, message);
            details.forEach(e::with);
            return e;
        }

        public Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("code", code);
            out.putAll(details);
            return out;
        }
    }

    public record PricedCart(List<PricedLine> lines, List<UnitLine> units, Totals totals, String currency,
                             List<Problem> problems) {
        public boolean ok() { return problems.isEmpty(); }
    }

    private final DistributorCatalogItemRepository catalogItems;
    private final DistributorCatalogService catalog;
    private final DistributorPackageRepository packages;
    private final DistributorPackageService packageService;
    private final DistributorProperties props;
    private final com.buyology.ecommerce.distributor.allocation.DistributorAllocationService allocations;

    public DistributorPricingService(DistributorCatalogItemRepository catalogItems, DistributorCatalogService catalog,
                                     DistributorPackageRepository packages, DistributorPackageService packageService,
                                     DistributorProperties props,
                                     com.buyology.ecommerce.distributor.allocation.DistributorAllocationService allocations) {
        this.catalogItems = catalogItems;
        this.catalog = catalog;
        this.packages = packages;
        this.packageService = packageService;
        this.props = props;
        this.allocations = allocations;
    }

    public BigDecimal deliveryFee(DeliveryOption option) {
        if (option == null) return Money.ZERO;
        return switch (option) {
            case STANDARD -> Money.of(props.getDelivery().getStandardFee());
            case EXPRESS -> Money.of(props.getDelivery().getExpressFee());
            case FREIGHT -> Money.of(props.getDelivery().getFreightFee());
            case PICKUP -> Money.ZERO;
        };
    }

    public Totals totals(BigDecimal subtotal, DeliveryOption option) {
        BigDecimal shipping = deliveryFee(option);
        BigDecimal rate = props.getVatRatePercent();
        BigDecimal goodsAndDelivery = Money.of(subtotal).add(shipping);
        BigDecimal vat = Money.percentOf(goodsAndDelivery, rate);
        return new Totals(Money.of(subtotal), shipping, rate, vat, Money.of(goodsAndDelivery.add(vat)));
    }

    /**
     * Prices the cart for a company. {@code lines} must already be validated as present (see the checkout
     * service); everything about the items themselves is checked here.
     */
    public PricedCart price(UUID companyId, String countryCode, List<CheckoutLineInput> requested, DeliveryOption option) {
        return price(companyId, countryCode, requested, option, null);
    }

    /** The same, at the prices of an accepted quote for the lines it covers ({@code terms} may be null). */
    public PricedCart price(UUID companyId, String countryCode, List<CheckoutLineInput> requested, DeliveryOption option,
                            QuoteTerms terms) {
        Instant now = Instant.now();
        List<Problem> problems = new ArrayList<>();
        Map<String, Integer> quantities = mergeLines(requested, problems);

        // Allocation lines: "allocation:<ref>|<itemId>" (see mergeLines), resolved against this company only.
        Map<String, com.buyology.ecommerce.distributor.allocation.DistributorAllocation> allocated = allocationsFor(companyId, quantities.keySet());
        List<UUID> productIds = new ArrayList<>();
        List<UUID> packageIds = new ArrayList<>();
        quantities.keySet().forEach(key -> {
            UUID id = UUID.fromString(key.substring(key.lastIndexOf(key.startsWith("allocation:") ? '|' : ':') + 1));
            if (key.startsWith("product:") || key.startsWith("allocation:")) productIds.add(id); else packageIds.add(id);
        });

        // An item can be in the cart twice (a catalog line and an allocation line): look each up once.
        Map<UUID, DistributorCatalogItem> products = productIds.isEmpty() ? Map.of()
                : catalogItems.findByIdIn(productIds.stream().distinct().toList()).stream()
                .collect(Collectors.toMap(DistributorCatalogItem::getId, Function.identity(), (a, b) -> a));
        Map<UUID, DistributorPackage> packs = packageIds.isEmpty() ? Map.of()
                : packages.findByIdIn(packageIds).stream().collect(Collectors.toMap(DistributorPackage::getId, Function.identity()));
        Map<UUID, List<DistributorPackageLine>> packLines = packageService.linesOf(packs.keySet());

        // Every item the cart touches, singly or inside a package, priced and counted together.
        Map<String, DistributorCatalogItem> itemsByCode = packageService.itemsFor(packLines.values());
        products.values().forEach(item -> itemsByCode.putIfAbsent(item.getItemCode(), item));
        Map<String, Integer> available = catalog.available(itemsByCode.values());
        Map<UUID, Long> ordered = packageService.orderedBy(companyId, packs.keySet());

        List<PricedLine> lines = new ArrayList<>();
        Map<String, Integer> unitsByCode = new LinkedHashMap<>();
        Map<String, Integer> allocationUnitsByCode = new LinkedHashMap<>();
        Map<String, BigDecimal> valueByCode = new LinkedHashMap<>();
        java.time.LocalDate today = java.time.LocalDate.now(com.buyology.ecommerce.common.utils.BusinessZone.ID);

        for (Map.Entry<String, Integer> entry : quantities.entrySet()) {
            String key = entry.getKey();
            int quantity = entry.getValue();
            if (key.startsWith("allocation:")) {
                // Drawn from an allocation: its agreed price and its reserved units, not the general stock.
                String ref = key.substring("allocation:".length(), key.lastIndexOf('|'));
                UUID itemId = UUID.fromString(key.substring(key.lastIndexOf('|') + 1));
                var allocation = allocated.get(ref);
                DistributorCatalogItem item = products.get(itemId);
                if (allocation == null || !allocation.holds(today) || !allocation.getCatalogItemId().equals(itemId) || item == null
                        || item.isRemovedFromErp() || item.isErpDisabled()) {
                    problems.add(problem(HttpStatus.CONFLICT, "allocation_unavailable", "This allocation cannot be ordered from",
                            "allocationId", allocation == null ? ref : allocation.getNumber()));
                    continue;
                }
                if (quantity > allocation.remaining()) {
                    problems.add(problem(HttpStatus.CONFLICT, "allocation_exceeded", "Only " + allocation.remaining()
                            + " unit(s) are left on " + allocation.getNumber(), "allocationId", allocation.getNumber(),
                            "remaining", allocation.remaining()));
                }
                BigDecimal unit = Money.of(allocation.getUnitPrice());
                BigDecimal listPrice = catalog.priceOf(item).amount();
                BigDecimal total = Money.times(unit, quantity);
                lines.add(new PricedLine(Kind.PRODUCT, itemId, item.getItemCode(), item.getName(), item.getImageUrl(),
                        item.getBrand(), item.getItemGroup(), 1, quantity,
                        listPrice == null ? Money.of(allocation.getListUnitPrice()) : listPrice, unit, total, null,
                        allocation.getId(), allocation.getNumber(), null, null));
                unitsByCode.merge(item.getItemCode(), quantity, Integer::sum);
                allocationUnitsByCode.merge(item.getItemCode(), quantity, Integer::sum);
                valueByCode.merge(item.getItemCode(), total, BigDecimal::add);
                continue;
            }
            UUID id = UUID.fromString(key.substring(key.indexOf(':') + 1));
            BigDecimal quoted = terms == null || terms.unitPrices() == null ? null : terms.unitPrices().get(key);
            if (key.startsWith("product:")) {
                DistributorCatalogItem item = products.get(id);
                if (item == null || !catalog.isListed(item)) {
                    problems.add(problem(HttpStatus.CONFLICT, "item_unavailable", "This product is no longer offered", "itemId", id));
                    continue;
                }
                if (quoted == null && quantity < item.getMinOrderQty()) {
                    problems.add(problem(HttpStatus.CONFLICT, "moq", "Order at least " + item.getMinOrderQty() + " of "
                            + item.getItemCode(), "itemId", id, "moq", item.getMinOrderQty()));
                }
                BigDecimal listPrice = catalog.priceOf(item).amount();
                BigDecimal unit = quoted != null ? Money.of(quoted) : listPrice;
                BigDecimal total = Money.times(unit, quantity);
                lines.add(new PricedLine(Kind.PRODUCT, id, item.getItemCode(), item.getName(), item.getImageUrl(),
                        item.getBrand(), item.getItemGroup(), 1, quantity, listPrice, unit, total, null, null, null,
                        quoted == null ? null : terms.quoteId(), quoted == null ? null : terms.quoteNumber()));
                unitsByCode.merge(item.getItemCode(), quantity, Integer::sum);
                valueByCode.merge(item.getItemCode(), total, BigDecimal::add);
            } else {
                DistributorPackage pkg = packs.get(id);
                List<DistributorPackageLine> pkgLines = packLines.getOrDefault(id, List.of());
                if (pkg == null) {
                    problems.add(problem(HttpStatus.CONFLICT, "package_unavailable", "This package is no longer offered",
                            "itemId", id, "reason", PackageRules.Reason.NOT_PUBLISHED.api()));
                    continue;
                }
                PackageRules.Availability availability = PackageRules.evaluate(pkg, pkgLines, itemsByCode, available,
                        catalog::isSellable, companyId, countryCode, ordered.getOrDefault(id, 0L), now);
                if (!availability.offered() || availability.reason() == PackageRules.Reason.ITEM_UNAVAILABLE) {
                    problems.add(problem(HttpStatus.CONFLICT, "package_unavailable", "This package cannot be bought now",
                            "itemId", id, "reason", availability.reason().api()));
                    continue;
                }
                if (availability.remaining() != null && quantity > availability.remaining()) {
                    problems.add(problem(HttpStatus.CONFLICT, "package_limit", "You can buy " + availability.remaining()
                            + " more of this package", "itemId", id, "remaining", availability.remaining()));
                }
                PricedLine packageLine = pricePackage(pkg, pkgLines, itemsByCode, quantity, unitsByCode, valueByCode,
                        quoted == null ? null : Money.of(quoted));
                lines.add(quoted == null ? packageLine : new PricedLine(packageLine.kind(), packageLine.itemId(),
                        packageLine.sku(), packageLine.name(), packageLine.image(), packageLine.brand(), packageLine.category(),
                        packageLine.unitsPerItem(), packageLine.quantity(), packageLine.listUnitPrice(),
                        packageLine.unitPrice(), packageLine.lineTotal(), packageLine.contents(), null, null,
                        terms.quoteId(), terms.quoteNumber()));
            }
        }

        // Stock, per item, across every line that needs it. Allocation units come out of their reservation, not the
        // general stock (which already excludes every allocation's units), but they must still be physically there.
        Map<String, Integer> physical = allocationUnitsByCode.isEmpty() ? Map.of() : catalog.physical(
                allocationUnitsByCode.keySet().stream().map(itemsByCode::get).filter(java.util.Objects::nonNull).toList());
        for (Map.Entry<String, Integer> entry : unitsByCode.entrySet()) {
            int fromAllocations = allocationUnitsByCode.getOrDefault(entry.getKey(), 0);
            int general = entry.getValue() - fromAllocations;
            int have = available.getOrDefault(entry.getKey(), 0);
            if (general > have) {
                problems.add(problem(HttpStatus.CONFLICT, "insufficient_stock", "Not enough stock of " + entry.getKey(),
                        "sku", entry.getKey(), "requested", general, "available", have));
            } else if (fromAllocations > 0 && entry.getValue() > physical.getOrDefault(entry.getKey(), 0)) {
                int there = physical.getOrDefault(entry.getKey(), 0);
                problems.add(problem(HttpStatus.CONFLICT, "insufficient_stock", "Not enough stock of " + entry.getKey(),
                        "sku", entry.getKey(), "requested", entry.getValue(), "available", there));
            }
        }

        BigDecimal subtotal = lines.stream().map(PricedLine::lineTotal).reduce(Money.ZERO, BigDecimal::add);
        List<UnitLine> units = new ArrayList<>();
        unitsByCode.forEach((code, count) -> {
            DistributorCatalogItem item = itemsByCode.get(code);
            BigDecimal value = valueByCode.getOrDefault(code, Money.ZERO);
            BigDecimal rate = count == 0 ? Money.ZERO : value.divide(BigDecimal.valueOf(count), 2, RoundingMode.HALF_UP);
            units.add(new UnitLine(code, item == null ? code : item.getName(), count, rate));
        });
        return new PricedCart(lines, units, totals(subtotal, option), props.getCurrency(), problems);
    }

    /**
     * A package line, with its price spread over its items in proportion to their catalog value, so the
     * per-item rates sent to ERPNext add up to what the distributor pays.
     */
    private PricedLine pricePackage(DistributorPackage pkg, List<DistributorPackageLine> pkgLines,
                                    Map<String, DistributorCatalogItem> itemsByCode, int quantity,
                                    Map<String, Integer> unitsByCode, Map<String, BigDecimal> valueByCode,
                                    BigDecimal quotedUnitPrice) {
        BigDecimal unitPrice = quotedUnitPrice != null ? quotedUnitPrice : Money.of(pkg.getPrice());
        BigDecimal lineTotal = Money.times(unitPrice, quantity);
        int unitsPerPackage = 0;
        BigDecimal separate = Money.ZERO;
        boolean allPriced = true;
        List<Content> contents = new ArrayList<>();
        for (DistributorPackageLine line : pkgLines) {
            DistributorCatalogItem item = itemsByCode.get(line.getItemCode());
            unitsPerPackage += line.getQuantity();
            contents.add(new Content(line.getItemCode(), item == null ? line.getItemCode() : item.getName(), line.getQuantity()));
            BigDecimal price = item == null ? null : catalog.priceOf(item).amount();
            if (price == null) allPriced = false; else separate = separate.add(Money.times(price, line.getQuantity()));
        }
        BigDecimal listUnitPrice = allPriced && separate.signum() > 0 ? Money.of(separate) : Money.of(pkg.getPrice());

        BigDecimal allocated = Money.ZERO;
        for (int i = 0; i < pkgLines.size(); i++) {
            DistributorPackageLine line = pkgLines.get(i);
            DistributorCatalogItem item = itemsByCode.get(line.getItemCode());
            BigDecimal share;
            if (i == pkgLines.size() - 1) {
                share = lineTotal.subtract(allocated);
            } else if (allPriced && separate.signum() > 0) {
                BigDecimal weight = Money.times(catalog.priceOf(item).amount(), line.getQuantity());
                share = lineTotal.multiply(weight).divide(separate, 2, RoundingMode.HALF_UP);
            } else {
                share = lineTotal.multiply(BigDecimal.valueOf(line.getQuantity()))
                        .divide(BigDecimal.valueOf(Math.max(1, unitsPerPackage)), 2, RoundingMode.HALF_UP);
            }
            allocated = allocated.add(share);
            unitsByCode.merge(line.getItemCode(), line.getQuantity() * quantity, Integer::sum);
            valueByCode.merge(line.getItemCode(), share, BigDecimal::add);
        }
        return new PricedLine(Kind.PACKAGE, pkg.getId(), pkg.getCode(), pkg.getName(), packageService.imageOf(pkg),
                null, null, Math.max(1, unitsPerPackage), quantity, listUnitPrice, unitPrice, lineTotal, contents);
    }

    /**
     * One entry per {@code kind:itemId}, duplicates added together; an allocation line is its own entry,
     * {@code allocation:<ref>|<itemId>}, apart from catalog lines of the same item. Bad lines become problems.
     */
    private static Map<String, Integer> mergeLines(List<CheckoutLineInput> requested, List<Problem> problems) {
        Map<String, Integer> out = new LinkedHashMap<>();
        if (requested == null) return out;
        for (CheckoutLineInput line : requested) {
            Kind kind = line == null ? null : Kind.fromApi(line.kind());
            int quantity = line == null || line.quantity() == null ? 0 : line.quantity();
            if (kind == null || line.itemId() == null || quantity < 1 || quantity > MAX_QUANTITY) {
                problems.add(problem(HttpStatus.BAD_REQUEST, "order_invalid", "Each line needs a kind, an item and a quantity",
                        "field", "lines"));
                continue;
            }
            String allocation = line.allocationId() == null || line.allocationId().isBlank() ? null : line.allocationId().trim();
            if (allocation != null && (kind != Kind.PRODUCT || allocation.length() > 40 || allocation.contains("|"))) {
                problems.add(problem(HttpStatus.CONFLICT, "allocation_unavailable", "Only a product line can come from an allocation",
                        "allocationId", allocation.length() > 40 ? allocation.substring(0, 40) : allocation));
                continue;
            }
            String key = allocation != null ? "allocation:" + allocation + "|" + line.itemId() : kind.api() + ":" + line.itemId();
            out.merge(key, quantity, (a, b) -> Math.min(MAX_QUANTITY, a + b));
        }
        return out;
    }

    private Map<String, com.buyology.ecommerce.distributor.allocation.DistributorAllocation> allocationsFor(UUID companyId,
                                                                                                           java.util.Set<String> keys) {
        List<String> refs = keys.stream().filter(k -> k.startsWith("allocation:"))
                .map(k -> k.substring("allocation:".length(), k.lastIndexOf('|'))).distinct().toList();
        if (refs.isEmpty() || allocations == null) return Map.of();
        return allocations.resolve(companyId, refs);
    }

    private static Problem problem(HttpStatus status, String code, String message, Object... pairs) {
        Map<String, Object> details = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) details.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return new Problem(status, code, message, details);
    }

    /** For tests and callers that only need the fee table. */
    public Map<DeliveryOption, BigDecimal> feeTable() {
        Map<DeliveryOption, BigDecimal> fees = new HashMap<>();
        for (DeliveryOption option : DeliveryOption.values()) fees.put(option, deliveryFee(option));
        return fees;
    }
}
