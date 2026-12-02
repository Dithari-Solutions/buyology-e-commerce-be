package com.buyology.ecommerce.distributor.store;

import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItemRepository;
import com.buyology.ecommerce.distributor.common.DistributorAudit;
import com.buyology.ecommerce.distributor.common.DistributorException;
import com.buyology.ecommerce.distributor.company.domain.DistributorCompany;
import com.buyology.ecommerce.distributor.company.repository.DistributorCompanyRepository;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrder;
import com.buyology.ecommerce.distributor.order.domain.DistributorOrderUnit;
import com.buyology.ecommerce.distributor.order.repository.DistributorOrderUnitRepository;
import com.buyology.ecommerce.erpnext.dto.ErpProduct;
import com.buyology.ecommerce.erpnext.service.ErpProductImportService;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.domain.ProductVariant;
import com.buyology.ecommerce.product.repository.ProductRepository;
import com.buyology.ecommerce.product.repository.ProductVariantRepository;
import com.buyology.ecommerce.store.domain.Store;
import com.buyology.ecommerce.store.domain.StoreProduct;
import com.buyology.ecommerce.store.domain.StoreProductVariant;
import com.buyology.ecommerce.store.repository.StoreProductRepository;
import com.buyology.ecommerce.store.repository.StoreProductVariantRepository;
import com.buyology.ecommerce.store.repository.StoreRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Adds a delivered order's units to the distributor's region store, as that store's OWN stock.
 *
 * <p>For each ERPNext item in the order: the storefront Product is found by SKU (= item code), or a product
 * variant with that SKU, or created from the catalog mirror through ErpProductImportService. The store gets a
 * StoreProduct for it (a new one inactive, out of the consumer channel and at price 0 until the distributor
 * sets a retail price in "My store"), and the units are added to that listing's own count
 * ({@code store_products.stock_on_hand}, V84) or, for a variant, to its per-store variant row.
 *
 * <p>The product-wide counts ({@code products.available_quantity} and {@code stock_quantity}) are never
 * touched: they are Dithari's own stock, shared by Dithari's stores and refreshed from ERPNext. Adding the
 * distributor's units there (what checkpoint 1 did) let the UAE store sell units sitting in the region, and
 * let an ERPNext import wipe them. A product created here therefore starts with no product-wide units at all.
 *
 * <p>Runs inside the transaction that marks the order delivered, and is exactly-once per order through
 * {@code stockPushedAt}; any refusal rolls the delivery back, so nothing is half-applied.
 */
@Service
public class DistributorStockPushService {

    private static final Logger log = LoggerFactory.getLogger(DistributorStockPushService.class);

    private final DistributorCompanyRepository companies;
    private final DistributorOrderUnitRepository units;
    private final DistributorCatalogItemRepository catalogItems;
    private final DistributorStoreStockRepository stock;
    private final StoreRepository stores;
    private final StoreProductRepository storeProducts;
    private final StoreProductVariantRepository storeVariants;
    private final ProductRepository products;
    private final ProductVariantRepository variants;
    private final ErpProductImportService importService;
    private final DistributorAudit audit;

    public DistributorStockPushService(DistributorCompanyRepository companies, DistributorOrderUnitRepository units,
                                       DistributorCatalogItemRepository catalogItems, DistributorStoreStockRepository stock,
                                       StoreRepository stores, StoreProductRepository storeProducts,
                                       StoreProductVariantRepository storeVariants, ProductRepository products,
                                       ProductVariantRepository variants, ErpProductImportService importService,
                                       DistributorAudit audit) {
        this.companies = companies;
        this.units = units;
        this.catalogItems = catalogItems;
        this.stock = stock;
        this.stores = stores;
        this.storeProducts = storeProducts;
        this.storeVariants = storeVariants;
        this.products = products;
        this.variants = variants;
        this.importService = importService;
        this.audit = audit;
    }

    /** The store a company's deliveries go to, or 409 {@code store_not_configured}. */
    public Store storeOf(DistributorCompany company) {
        if (company.getStoreId() == null) {
            throw DistributorException.conflict("store_not_configured",
                    "Link the distributor to its regional store before delivering");
        }
        return stores.findByIdAndDeletedAtIsNull(company.getStoreId())
                .orElseThrow(() -> DistributorException.conflict("store_not_configured",
                        "The distributor's regional store no longer exists"));
    }

    /**
     * Pushes the order's units into the store. Must run inside the delivering transaction; throws when it
     * cannot, which rolls the delivery back so nothing is half-applied.
     *
     * @return the number of units added, 0 when the order was already pushed
     */
    public int push(DistributorOrder order) {
        if (order.getStockPushedAt() != null) return 0;
        DistributorCompany company = companies.findById(order.getCompanyId()).orElseThrow(DistributorException::notFound);
        Store store = storeOf(company);
        List<DistributorOrderUnit> orderUnits = units.findByOrderIdOrderByItemCodeAsc(order.getId());
        Map<String, DistributorCatalogItem> mirror = catalogItems.findByItemCodeIn(
                        orderUnits.stream().map(DistributorOrderUnit::getItemCode).toList()).stream()
                .collect(Collectors.toMap(DistributorCatalogItem::getItemCode, Function.identity()));
        Instant now = Instant.now();
        int added = 0;
        for (DistributorOrderUnit unit : orderUnits) {
            DistributorCatalogItem item = mirror.get(unit.getItemCode());
            ProductVariant variant = null;
            Product product = products.findBySku(unit.getItemCode()).orElse(null);
            if (product == null) {
                variant = variants.findBySku(unit.getItemCode()).orElse(null);
                product = variant == null ? null : variant.getProduct();
            }
            if (product == null) {
                // Created with NO product-wide units: the delivered units are the store's, below. Dithari's
                // own stock of the item arrives with an ERPNext import, as for any other product.
                importService.importItem(asErpProduct(unit, item), 0);
                product = products.findBySku(unit.getItemCode()).orElseThrow(() -> new IllegalStateException(
                        "The product for " + unit.getItemCode() + " was not created"));
            }

            StoreProduct listing = storeProducts.findByStore_IdAndProduct_Id(store.getId(), product.getId()).orElse(null);
            DistributorStoreStock row = listing == null ? null : stock.findByStoreProductId(listing.getId()).orElse(null);
            if (row != null && !row.getCompanyId().equals(company.getId())) {
                throw DistributorException.conflict("store_listing_conflict",
                        "Another distributor already stocks " + unit.getItemCode() + " in this store");
            }
            if (listing != null && row == null && !listing.keepsOwnStock() && listing.isOnConsumerSale()) {
                // Dithari itself sells this product in the store from its own stock. Turning that listing into
                // the distributor's would silently change what Dithari's customers can buy, so the delivery
                // stops here: take Dithari's listing off sale (or remove it) first, then deliver again.
                throw DistributorException.conflict("store_listing_conflict",
                        "Dithari already sells " + unit.getItemCode() + " in this store from its own stock; "
                                + "take that listing off sale first");
            }

            boolean variantUnits = variant != null;
            if (listing == null) {
                listing = new StoreProduct(store, product, BigDecimal.ZERO);
                listing.setIsActive(false);
                listing.setB2cEnabled(false);
                listing.setB2bEnabled(false);
                // Born with its own count: the delivered units, or 0 when they go to a variant row.
                listing.setStockOnHand(variantUnits ? 0 : unit.getUnits());
                listing = storeProducts.save(listing);
            } else {
                if (listing.getDeletedAt() != null) {
                    // Removed earlier: bring it back, switched off, for the distributor to price again.
                    listing.setDeletedAt(null);
                    listing.setIsActive(false);
                    listing = storeProducts.save(listing);
                }
                // A statement, never the entity: checkout takes from the same count concurrently.
                storeProducts.receiveStoreStock(listing.getId(), variantUnits ? 0 : unit.getUnits());
            }
            if (variantUnits) {
                addToVariant(store, listing, product, variant, unit.getUnits());
            }

            if (row == null) {
                row = new DistributorStoreStock();
                row.setCompanyId(company.getId());
                row.setStoreId(store.getId());
                row.setStoreProductId(listing.getId());
                row.setProductId(product.getId());
                row.setItemCode(unit.getItemCode());
                row.setFirstReceivedAt(now);
            }
            row.setName(cut(item != null ? item.getName() : unit.getItemName(), 255));
            row.setImageUrl(item != null ? item.getImageUrl() : row.getImageUrl());
            row.setUnitsReceived(row.getUnitsReceived() + unit.getUnits());
            row.setLastReceivedAt(now);
            stock.save(row);
            added += unit.getUnits();
        }
        order.setStockPushedAt(now);
        order.setStockPushError(null);
        audit.success("DISTRIBUTOR_STOCK_PUSH", DistributorAudit.ORDER, order.getId(), "order", order.getNumber(),
                "count", added);
        log.info("[DISTRIBUTOR] order {}: {} unit(s) added to the own stock of store {}", order.getNumber(), added,
                store.getId());
        return added;
    }

    /** Delivered units of a variant SKU: its row in this store, created when the store had none. */
    private void addToVariant(Store store, StoreProduct listing, Product product, ProductVariant variant, int count) {
        StoreProductVariant row = storeVariants.findByStoreProduct_IdAndVariant_Id(listing.getId(), variant.getId())
                .orElse(null);
        if (row == null) {
            row = new StoreProductVariant(listing, variant, listing.getStorePrice() == null ? BigDecimal.ZERO
                    : listing.getStorePrice());
            row.setIsActive(true);
            row.setStock(count);
            storeVariants.save(row);
        } else {
            storeVariants.incrementStock(store.getId(), product.getId(), variant.getId(), count);
        }
    }

    /** The ERPNext item as the import expects it, from the mirror (no call to ERPNext). */
    static ErpProduct asErpProduct(DistributorOrderUnit unit, DistributorCatalogItem item) {
        if (item == null) {
            return new ErpProduct(unit.getItemCode(), unit.getItemCode(), unit.getItemName(), null, null, null, null,
                    null, null, false);
        }
        return new ErpProduct(item.getItemCode(), item.getItemCode(), item.getName(), item.getDescription(),
                item.getItemGroup(), item.getBrand(),
                item.getStandardRate() == null ? null : item.getStandardRate().doubleValue(), item.getStockUom(),
                item.getImageUrl(), false);
    }

    private static String cut(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max);
    }
}
