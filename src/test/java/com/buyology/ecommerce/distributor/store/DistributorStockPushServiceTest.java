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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Delivery puts the units into the region store as that store's OWN stock: product created if missing (with
 * no product-wide units), listing inactive, units on the listing's own count or its variant row, and never on
 * the product-wide counts that Dithari's stores sell from.
 */
class DistributorStockPushServiceTest {

    private final DistributorCompanyRepository companies = mock(DistributorCompanyRepository.class);
    private final DistributorOrderUnitRepository units = mock(DistributorOrderUnitRepository.class);
    private final DistributorCatalogItemRepository catalog = mock(DistributorCatalogItemRepository.class);
    private final DistributorStoreStockRepository stock = mock(DistributorStoreStockRepository.class);
    private final StoreRepository stores = mock(StoreRepository.class);
    private final StoreProductRepository storeProducts = mock(StoreProductRepository.class);
    private final StoreProductVariantRepository storeVariants = mock(StoreProductVariantRepository.class);
    private final ProductRepository products = mock(ProductRepository.class);
    private final ProductVariantRepository variants = mock(ProductVariantRepository.class);
    private final ErpProductImportService importService = mock(ErpProductImportService.class);
    private final DistributorStockPushService service = new DistributorStockPushService(companies, units, catalog, stock,
            stores, storeProducts, storeVariants, products, variants, importService, mock(DistributorAudit.class));

    private final DistributorCompany company = new DistributorCompany();
    private final Store store = new Store();
    private final DistributorOrder order = new DistributorOrder();

    @BeforeEach
    void setUp() {
        company.setId(UUID.randomUUID());
        store.setId(UUID.randomUUID());
        company.setStoreId(store.getId());
        order.setId(UUID.randomUUID());
        order.setCompanyId(company.getId());
        order.setNumber("DO-261129-0001");
        when(companies.findById(company.getId())).thenReturn(Optional.of(company));
        when(stores.findByIdAndDeletedAtIsNull(store.getId())).thenReturn(Optional.of(store));
        DistributorCatalogItem mirror = new DistributorCatalogItem();
        mirror.setItemCode("LAPTOP-1");
        mirror.setName("Laptop One");
        mirror.setImageUrl("https://erp.example/files/laptop.png");
        when(catalog.findByItemCodeIn(anyCollection())).thenReturn(List.of(mirror));
        when(units.findByOrderIdOrderByItemCodeAsc(order.getId()))
                .thenReturn(List.of(new DistributorOrderUnit(order.getId(), "LAPTOP-1", "Laptop One", 6, new BigDecimal("900"))));
        when(storeProducts.save(any(StoreProduct.class))).thenAnswer(call -> {
            StoreProduct listing = call.getArgument(0);
            if (listing.getId() == null) listing.setId(UUID.randomUUID());
            return listing;
        });
        when(stock.findByStoreProductId(any())).thenReturn(Optional.empty());
        when(variants.findBySku(any())).thenReturn(Optional.empty());
    }

    private static Product product(String sku) {
        Product product = new Product();
        product.setId(UUID.randomUUID());
        product.setSku(sku);
        return product;
    }

    @Test
    void aNewItemBecomesAProductWithNoProductWideUnitsAndAListingThatOwnsThem() {
        Product created = product("LAPTOP-1");
        when(products.findBySku("LAPTOP-1")).thenReturn(Optional.empty(), Optional.of(created));

        int added = service.push(order);

        assertThat(added).isEqualTo(6);
        ArgumentCaptor<ErpProduct> erpItem = ArgumentCaptor.forClass(ErpProduct.class);
        // 0: the product-wide count is Dithari's stock, and these units are not Dithari's.
        verify(importService).importItem(erpItem.capture(), eq(0.0));
        assertThat(erpItem.getValue().itemCode()).isEqualTo("LAPTOP-1");
        assertThat(erpItem.getValue().itemName()).isEqualTo("Laptop One");
        verify(products, never()).returnAvailableQuantity(any(), anyInt());

        ArgumentCaptor<StoreProduct> listing = ArgumentCaptor.forClass(StoreProduct.class);
        verify(storeProducts).save(listing.capture());
        assertThat(listing.getValue().getIsActive()).isFalse();
        assertThat(listing.getValue().getB2cEnabled()).isFalse();
        assertThat(listing.getValue().getStorePrice()).isEqualByComparingTo("0");
        assertThat(listing.getValue().getStore()).isSameAs(store);
        assertThat(listing.getValue().getStockOnHand()).as("born owning the delivered units").isEqualTo(6);
        verify(storeProducts, never()).receiveStoreStock(any(), anyInt());

        ArgumentCaptor<DistributorStoreStock> row = ArgumentCaptor.forClass(DistributorStoreStock.class);
        verify(stock).save(row.capture());
        assertThat(row.getValue().getUnitsReceived()).isEqualTo(6);
        assertThat(row.getValue().getCompanyId()).isEqualTo(company.getId());
        assertThat(row.getValue().getName()).isEqualTo("Laptop One");
        assertThat(order.getStockPushedAt()).isNotNull();
    }

    @Test
    void anExistingListingGetsTheUnitsOnItsOwnCountAndTheProductWideCountsAreLeftAlone() {
        Product existing = product("LAPTOP-1");
        when(products.findBySku("LAPTOP-1")).thenReturn(Optional.of(existing));
        StoreProduct listing = new StoreProduct(store, existing, new BigDecimal("1299.00"));
        listing.setId(UUID.randomUUID());
        listing.setIsActive(true);
        listing.setStockOnHand(4);
        when(storeProducts.findByStore_IdAndProduct_Id(store.getId(), existing.getId())).thenReturn(Optional.of(listing));
        DistributorStoreStock row = new DistributorStoreStock();
        row.setCompanyId(company.getId());
        row.setUnitsReceived(4);
        when(stock.findByStoreProductId(listing.getId())).thenReturn(Optional.of(row));

        service.push(order);

        verify(importService, never()).importItem(any(), anyDouble());
        // The store's count, by statement (checkout takes from it concurrently).
        verify(storeProducts).receiveStoreStock(listing.getId(), 6);
        verify(products, never()).returnAvailableQuantity(any(), anyInt());
        verify(products, never()).markInStockIfAvailableReplenished(any());
        verify(products, never()).incrementStock(any(), anyInt());
        assertThat(listing.getIsActive()).as("a live listing stays live").isTrue();
        assertThat(row.getUnitsReceived()).isEqualTo(10);
    }

    @Test
    void aVariantSkuGoesToThatVariantsRowInTheStore() {
        Product parent = product("PHONE");
        ProductVariant variant = new ProductVariant();
        variant.setId(UUID.randomUUID());
        variant.setProduct(parent);
        when(units.findByOrderIdOrderByItemCodeAsc(order.getId()))
                .thenReturn(List.of(new DistributorOrderUnit(order.getId(), "PHONE-128-BLK", "Phone 128 black", 5, BigDecimal.TEN)));
        when(products.findBySku("PHONE-128-BLK")).thenReturn(Optional.empty());
        when(variants.findBySku("PHONE-128-BLK")).thenReturn(Optional.of(variant));

        service.push(order);

        verify(importService, never()).importItem(any(), anyDouble());
        ArgumentCaptor<StoreProduct> listing = ArgumentCaptor.forClass(StoreProduct.class);
        verify(storeProducts).save(listing.capture());
        assertThat(listing.getValue().getProduct()).isSameAs(parent);
        assertThat(listing.getValue().getStockOnHand()).as("own stock on, the units are on the variant").isZero();
        ArgumentCaptor<StoreProductVariant> row = ArgumentCaptor.forClass(StoreProductVariant.class);
        verify(storeVariants).save(row.capture());
        assertThat(row.getValue().getVariant()).isSameAs(variant);
        assertThat(row.getValue().getStock()).isEqualTo(5);
        verify(products, never()).returnAvailableQuantity(any(), anyInt());
    }

    @Test
    void anExistingVariantRowGetsTheUnitsByStatement() {
        Product parent = product("PHONE");
        ProductVariant variant = new ProductVariant();
        variant.setId(UUID.randomUUID());
        variant.setProduct(parent);
        when(units.findByOrderIdOrderByItemCodeAsc(order.getId()))
                .thenReturn(List.of(new DistributorOrderUnit(order.getId(), "PHONE-128-BLK", "Phone 128 black", 5, BigDecimal.TEN)));
        when(products.findBySku("PHONE-128-BLK")).thenReturn(Optional.empty());
        when(variants.findBySku("PHONE-128-BLK")).thenReturn(Optional.of(variant));
        StoreProduct listing = new StoreProduct(store, parent, BigDecimal.ONE);
        listing.setId(UUID.randomUUID());
        listing.setStockOnHand(0);
        when(storeProducts.findByStore_IdAndProduct_Id(store.getId(), parent.getId())).thenReturn(Optional.of(listing));
        StoreProductVariant existingRow = new StoreProductVariant(listing, variant, BigDecimal.ONE);
        when(storeVariants.findByStoreProduct_IdAndVariant_Id(listing.getId(), variant.getId())).thenReturn(Optional.of(existingRow));

        service.push(order);

        verify(storeProducts).receiveStoreStock(listing.getId(), 0);
        verify(storeVariants).incrementStock(store.getId(), parent.getId(), variant.getId(), 5);
        verify(storeVariants, never()).save(any());
    }

    @Test
    void dithariSellingTheProductInTheStoreFromItsOwnStockStopsTheDelivery() {
        Product existing = product("LAPTOP-1");
        when(products.findBySku("LAPTOP-1")).thenReturn(Optional.of(existing));
        StoreProduct dithariListing = new StoreProduct(store, existing, new BigDecimal("999.00"));
        dithariListing.setId(UUID.randomUUID());
        dithariListing.setIsActive(true);
        dithariListing.setB2cEnabled(true);
        when(storeProducts.findByStore_IdAndProduct_Id(store.getId(), existing.getId())).thenReturn(Optional.of(dithariListing));

        assertThatThrownBy(() -> service.push(order))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("store_listing_conflict"));
        verify(storeProducts, never()).receiveStoreStock(any(), anyInt());
        verify(stock, never()).save(any());
        assertThat(order.getStockPushedAt()).isNull();
    }

    @Test
    void anOffSaleListingWithoutOwnStockIsTakenOverForTheDistributor() {
        Product existing = product("LAPTOP-1");
        when(products.findBySku("LAPTOP-1")).thenReturn(Optional.of(existing));
        StoreProduct offSale = new StoreProduct(store, existing, BigDecimal.ZERO);
        offSale.setId(UUID.randomUUID());
        offSale.setIsActive(false);
        when(storeProducts.findByStore_IdAndProduct_Id(store.getId(), existing.getId())).thenReturn(Optional.of(offSale));

        service.push(order);

        verify(storeProducts).receiveStoreStock(offSale.getId(), 6);
    }

    @Test
    void anAlreadyPushedOrderIsNotPushedTwice() {
        order.setStockPushedAt(Instant.now());
        assertThat(service.push(order)).isZero();
        verifyNoInteractions(importService, storeProducts, stock, products, storeVariants);
    }

    @Test
    void noLinkedStoreRefusesTheDelivery() {
        company.setStoreId(null);
        assertThatThrownBy(() -> service.push(order))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("store_not_configured"));
    }

    @Test
    void anotherDistributorsListingIsNotTouched() {
        Product existing = product("LAPTOP-1");
        when(products.findBySku("LAPTOP-1")).thenReturn(Optional.of(existing));
        StoreProduct listing = new StoreProduct(store, existing, BigDecimal.ONE);
        listing.setId(UUID.randomUUID());
        listing.setStockOnHand(3);
        when(storeProducts.findByStore_IdAndProduct_Id(store.getId(), existing.getId())).thenReturn(Optional.of(listing));
        DistributorStoreStock theirs = new DistributorStoreStock();
        theirs.setCompanyId(UUID.randomUUID());
        when(stock.findByStoreProductId(listing.getId())).thenReturn(Optional.of(theirs));
        assertThatThrownBy(() -> service.push(order))
                .isInstanceOfSatisfying(DistributorException.class, e -> assertThat(e.getCode()).isEqualTo("store_listing_conflict"));
        verify(storeProducts, never()).receiveStoreStock(any(), anyInt());
    }
}
