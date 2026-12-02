package com.buyology.ecommerce.distributor.savedcart;

import com.buyology.ecommerce.distributor.access.DistributorPrincipal;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.PriceTier;
import com.buyology.ecommerce.distributor.catalog.CatalogDtos.ProductView;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogService;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderLine;
import com.buyology.ecommerce.distributor.packages.DistributorPackageService;
import com.buyology.ecommerce.distributor.packages.PackageDtos.PackageDetails;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Saved carts, server-side and per member: save, list, rename, replace, delete, and load, which re-reads the
 * catalog so what goes back into the dashboard's cart has today's prices and stock (nothing is held).
 */
@Service
public class DistributorSavedCartService {

    public static final int MAX_PER_MEMBER = 50;
    public static final int MAX_LINES = 100;
    private static final TypeReference<List<SavedLine>> LINES = new TypeReference<>() {};

    public record LineInput(String kind, UUID itemId, Integer quantity) {}

    public record SaveInput(String name, List<LineInput> lines) {}

    public record SavedLine(String kind, UUID itemId, String sku, String name, int quantity) {}

    public record SavedCartView(UUID id, String name, Instant createdAt, Instant updatedAt, String createdBy,
                                List<SavedLine> lines) {}

    /** A cart line as the dashboard's {@code CartItemInput} expects it, with the saved quantity. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LoadItem(String kind, UUID itemId, String sku, String name, String image, int moq, int maxQuantity,
                           List<PriceTier> priceTiers, BigDecimal unitPrice, String brand, String category, int unitsPerItem,
                           int quantity) {}

    public record Unavailable(String kind, UUID itemId, String sku, String name, int quantity, String reason) {}

    public record LoadView(SavedCartView savedCart, List<LoadItem> items, List<Unavailable> unavailable) {}

    private final DistributorSavedCartRepository carts;
    private final DistributorCatalogItemRepository catalogItems;
    private final DistributorCatalogService catalog;
    private final DistributorPackageService packages;
    private final DistributorAudit audit;
    private final ObjectMapper objectMapper;

    public DistributorSavedCartService(DistributorSavedCartRepository carts, DistributorCatalogItemRepository catalogItems,
                                       DistributorCatalogService catalog, DistributorPackageService packages,
                                       DistributorAudit audit, ObjectMapper objectMapper) {
        this.carts = carts;
        this.catalogItems = catalogItems;
        this.catalog = catalog;
        this.packages = packages;
        this.audit = audit;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public List<SavedCartView> list(DistributorPrincipal principal) {
        return carts.findByMemberIdOrderByUpdatedAtDesc(principal.memberId()).stream().map(this::view).toList();
    }

    @Transactional
    public SavedCartView create(DistributorPrincipal principal, SaveInput input) {
        String name = name(input == null ? null : input.name());
        List<SavedLine> lines = lines(principal, input == null ? null : input.lines());
        if (carts.countByMemberId(principal.memberId()) >= MAX_PER_MEMBER) {
            throw DistributorException.conflict("saved_carts_limit", "You can keep up to " + MAX_PER_MEMBER + " saved carts");
        }
        DistributorSavedCart cart = new DistributorSavedCart();
        cart.setCompanyId(principal.companyId());
        cart.setMemberId(principal.memberId());
        cart.setCreatedByName(principal.name());
        cart.setName(name);
        cart.setLinesJson(json(lines));
        DistributorSavedCart saved = carts.save(cart);
        audit.success("DISTRIBUTOR_SAVED_CART_CREATE", "DistributorSavedCart", saved.getId(), "count", lines.size());
        return view(saved);
    }

    @Transactional
    public SavedCartView update(DistributorPrincipal principal, UUID id, SaveInput input) {
        DistributorSavedCart cart = carts.findByIdAndMemberId(id, principal.memberId()).orElseThrow(DistributorException::notFound);
        if (input == null || (input.name() == null && input.lines() == null)) {
            throw DistributorException.invalid("body", "Send a name and/or lines");
        }
        if (input.name() != null) cart.setName(name(input.name()));
        if (input.lines() != null) cart.setLinesJson(json(lines(principal, input.lines())));
        cart.setUpdatedAt(Instant.now());
        carts.save(cart);
        audit.success("DISTRIBUTOR_SAVED_CART_UPDATE", "DistributorSavedCart", cart.getId());
        return view(cart);
    }

    @Transactional
    public void delete(DistributorPrincipal principal, UUID id) {
        DistributorSavedCart cart = carts.findByIdAndMemberId(id, principal.memberId()).orElseThrow(DistributorException::notFound);
        carts.delete(cart);
        audit.success("DISTRIBUTOR_SAVED_CART_DELETE", "DistributorSavedCart", id);
    }

    @Transactional(readOnly = true)
    public LoadView load(DistributorPrincipal principal, UUID id) {
        DistributorSavedCart cart = carts.findByIdAndMemberId(id, principal.memberId()).orElseThrow(DistributorException::notFound);
        List<SavedLine> lines = parse(cart.getLinesJson());
        Map<UUID, DistributorCatalogItem> items = catalogItems.findByIdIn(lines.stream()
                        .filter(l -> "product".equals(l.kind())).map(SavedLine::itemId).toList()).stream()
                .collect(Collectors.toMap(DistributorCatalogItem::getId, Function.identity()));
        Map<String, Integer> available = catalog.available(items.values());
        List<LoadItem> out = new ArrayList<>();
        List<Unavailable> unavailable = new ArrayList<>();
        for (SavedLine line : lines) {
            if ("product".equals(line.kind())) {
                DistributorCatalogItem item = items.get(line.itemId());
                if (item == null || !catalog.isListed(item)) {
                    unavailable.add(new Unavailable(line.kind(), line.itemId(), line.sku(), line.name(), line.quantity(), "item_unavailable"));
                    continue;
                }
                ProductView product = catalog.toProduct(item, available.getOrDefault(item.getItemCode(), 0));
                if (product.stock() <= 0) {
                    unavailable.add(new Unavailable(line.kind(), line.itemId(), product.sku(), product.name(), line.quantity(), "out_of_stock"));
                    continue;
                }
                out.add(new LoadItem("product", product.id(), product.sku(), product.name(), product.image(), product.moq(),
                        product.stock(), product.priceTiers(), product.unitPrice(), product.brand(), product.category(), 1,
                        line.quantity()));
            } else {
                PackageDetails pkg;
                try {
                    pkg = packages.getForCompany(principal.companyId(), line.itemId());
                } catch (DistributorException e) {
                    unavailable.add(new Unavailable(line.kind(), line.itemId(), line.sku(), line.name(), line.quantity(), "package_unavailable"));
                    continue;
                }
                if (!pkg.buyable()) {
                    unavailable.add(new Unavailable(line.kind(), line.itemId(), pkg.sku(), pkg.name(), line.quantity(),
                            "out_of_stock".equals(pkg.unavailableReason()) ? "out_of_stock" : "package_unavailable"));
                    continue;
                }
                out.add(new LoadItem("package", pkg.id(), pkg.sku(), pkg.name(), pkg.image(), 1,
                        pkg.remainingForYou() == null ? pkg.stock() : Math.min(pkg.stock(), pkg.remainingForYou()),
                        List.of(new PriceTier(1, pkg.price())), pkg.price(), null, null, Math.max(1, pkg.totalUnits()),
                        line.quantity()));
            }
        }
        return new LoadView(view(cart), out, unavailable);
    }

    // ── helpers ──────────────────────────────────────────────────────────────────

    private static String name(String value) {
        String trimmed = value == null ? "" : value.trim();
        if (trimmed.isEmpty()) throw DistributorException.badRequest("name_required", "Name the cart");
        if (trimmed.length() > 80) throw DistributorException.invalid("name", "The name is 80 characters at most");
        return trimmed;
    }

    /** The lines, with their SKU and name from the catalog (so the list reads well even if an item goes away). */
    private List<SavedLine> lines(DistributorPrincipal principal, List<LineInput> input) {
        if (input == null || input.isEmpty()) throw DistributorException.badRequest("cart_empty", "The cart is empty");
        if (input.size() > MAX_LINES) throw DistributorException.invalid("lines", "A saved cart has up to 100 lines");
        Map<String, Integer> merged = new LinkedHashMap<>();
        for (LineInput line : input) {
            DistributorOrderLine.Kind kind = line == null ? null : DistributorOrderLine.Kind.fromApi(line.kind());
            int quantity = line == null || line.quantity() == null ? 0 : line.quantity();
            if (kind == null || line.itemId() == null || quantity < 1 || quantity > 100_000) {
                throw DistributorException.invalid("lines", "Each line needs a kind, an item and a quantity");
            }
            merged.merge(kind.api() + ":" + line.itemId(), quantity, (a, b) -> Math.min(100_000, a + b));
        }
        List<UUID> productIds = merged.keySet().stream().filter(k -> k.startsWith("product:"))
                .map(k -> UUID.fromString(k.substring(8))).toList();
        Map<UUID, DistributorCatalogItem> items = productIds.isEmpty() ? Map.of() : catalogItems.findByIdIn(productIds).stream()
                .collect(Collectors.toMap(DistributorCatalogItem::getId, Function.identity()));
        List<SavedLine> out = new ArrayList<>();
        merged.forEach((key, quantity) -> {
            String kind = key.substring(0, key.indexOf(':'));
            UUID itemId = UUID.fromString(key.substring(key.indexOf(':') + 1));
            if ("product".equals(kind)) {
                DistributorCatalogItem item = items.get(itemId);
                if (item == null) throw DistributorException.conflict("item_unavailable", "This product is not offered").with("itemId", itemId);
                out.add(new SavedLine(kind, itemId, item.getItemCode(), item.getName(), quantity));
            } else {
                PackageDetails pkg;
                try {
                    pkg = packages.getForCompany(principal.companyId(), itemId);
                } catch (DistributorException e) {
                    throw DistributorException.conflict("package_unavailable", "This package is not offered").with("itemId", itemId);
                }
                out.add(new SavedLine(kind, itemId, pkg.sku(), pkg.name(), quantity));
            }
        });
        return out;
    }

    private SavedCartView view(DistributorSavedCart cart) {
        return new SavedCartView(cart.getId(), cart.getName(), cart.getCreatedAt(), cart.getUpdatedAt(), cart.getCreatedByName(),
                parse(cart.getLinesJson()));
    }

    private List<SavedLine> parse(String json) {
        try {
            return objectMapper.readValue(json, LINES);
        } catch (Exception e) {
            return List.of();
        }
    }

    private String json(List<SavedLine> lines) {
        try {
            return objectMapper.writeValueAsString(lines);
        } catch (Exception e) {
            throw new IllegalStateException("Could not save the cart", e);
        }
    }
}
