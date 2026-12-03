package com.buyology.ecommerce.product.repository;

import com.buyology.ecommerce.product.domain.Brand;
import com.buyology.ecommerce.product.domain.BrandTranslation;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.domain.ProductCategory;
import com.buyology.ecommerce.product.domain.ProductCategoryTranslation;
import com.buyology.ecommerce.product.domain.ProductTranslation;
import com.buyology.ecommerce.product.domain.ProductVariant;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The admin product list query against a real Postgres: every sort in both directions, the "no value
 * sorts last" rule, the tie-breaker, the widened search, the category filter and the count.
 *
 * <p>Against Postgres rather than H2 because the reason this query exists is a Postgres rule: ORDER BY
 * on a joined column is refused under SELECT DISTINCT, which the old query needed.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
class AdminProductSearchIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    private static final Collection<UUID> ANY_CATEGORY = List.of(new UUID(0L, 0L));

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private ProductVariantRepository variantRepository;

    @Autowired
    private EntityManager em;

    private ProductCategory computers;
    private Product macbook;     // Laptops, brand Apple, qty 5,    2026-01-01
    private Product xps;         // Laptops,              qty null, 2026-01-02
    private Product airpods;     // Audio, variant SKU,   qty 0,    2026-01-03
    private Product cable;       // no EN title, category with no EN name, qty 10, 2026-01-04
    private Product trashed;     // DELETED,                         2026-01-05
    private Product desktop;     // Computers, INACTIVE,  qty 3,    2026-01-06

    @BeforeEach
    void seed() {
        computers = category(null, "Computers");
        ProductCategory laptops = category(computers, "Laptops");
        ProductCategory audio = category(null, "Audio");
        ProductCategory misc = category(null, null);
        em.persist(new ProductCategoryTranslation(misc, "AZ", "Müxtəlif", null, "muxtelif-" + UUID.randomUUID()));

        Brand apple = new Brand();
        em.persist(apple);
        em.persist(new BrandTranslation(apple, "EN", "Apple"));

        macbook = product("MBP-14", laptops, apple, "ACTIVE", 5, "MacBook Pro", "2026-01-01T00:00:00Z");
        xps = product("XPS-13", laptops, null, "ACTIVE", null, "Dell XPS", "2026-01-02T00:00:00Z");
        airpods = product("AIRPODS", audio, null, "ACTIVE", 0, "AirPods", "2026-01-03T00:00:00Z");
        em.persist(new ProductVariant(airpods, "AIRPODS-PRO-2"));
        cable = product("CABLE", misc, null, "ACTIVE", 10, null, "2026-01-04T00:00:00Z");
        em.persist(new ProductTranslation(cable, "AZ", "Kabel", null, "kabel-" + UUID.randomUUID()));
        trashed = product("TRASHED", audio, null, "DELETED", 1, "Aaa trashed", "2026-01-05T00:00:00Z");
        desktop = product("DESK-1", computers, null, "INACTIVE", 3, "Desktop", "2026-01-06T00:00:00Z");

        em.flush();
        for (Product p : List.of(macbook, xps, airpods, cable, trashed, desktop)) {
            em.createNativeQuery("UPDATE products SET created_at = :t WHERE id = :id")
                    .setParameter("t", p.getCreatedAt())
                    .setParameter("id", p.getId())
                    .executeUpdate();
        }
        em.clear();
    }

    private ProductCategory category(ProductCategory parent, String nameEn) {
        ProductCategory c = new ProductCategory(parent, "ACTIVE");
        em.persist(c);
        if (nameEn != null) {
            em.persist(new ProductCategoryTranslation(c, "EN", nameEn, null, "cat-" + UUID.randomUUID()));
        }
        return c;
    }

    private Product product(String sku, ProductCategory category, Brand brand, String status,
                            Integer available, String titleEn, String createdAt) {
        Product p = new Product(category, brand, Product.ProductType.SIMPLE, false, null,
                sku, status, Product.AvailabilityStatus.IN_STOCK, false, false);
        p.setAvailableQuantity(available);
        em.persist(p);
        if (titleEn != null) {
            em.persist(new ProductTranslation(p, "EN", titleEn, null, "p-" + UUID.randomUUID()));
        }
        // Remembered here, written by the native UPDATE in seed(): prePersist stamps "now".
        p.setCreatedAt(Instant.parse(createdAt));
        return p;
    }

    private Page<Product> search(String q, String status, String sort, String dir) {
        return productRepository.searchAdminSorted(q, status, false, ANY_CATEGORY, "EN", sort, dir,
                PageRequest.of(0, 20));
    }

    private static List<String> skus(Page<Product> page) {
        return page.getContent().stream().map(Product::getSku).toList();
    }

    // ── Sorting ──────────────────────────────────────────────────────────────

    @Test
    void theDefaultIsNewestFirstAndTrashIsLeftOut() {
        Page<Product> page = search("", null, "createdAt", "desc");

        assertEquals(List.of("DESK-1", "CABLE", "AIRPODS", "XPS-13", "MBP-14"), skus(page));
        assertEquals(5, page.getTotalElements());
    }

    @Test
    void oldestFirst() {
        assertEquals(List.of("MBP-14", "XPS-13", "AIRPODS", "CABLE", "DESK-1"),
                skus(search("", null, "createdAt", "asc")));
    }

    @Test
    void byNameIgnoringCaseWithNoTitleInThisLanguageLast() {
        assertEquals(List.of("AIRPODS", "XPS-13", "DESK-1", "MBP-14", "CABLE"),
                skus(search("", null, "name", "asc")));
        assertEquals(List.of("MBP-14", "DESK-1", "XPS-13", "AIRPODS", "CABLE"),
                skus(search("", null, "name", "desc")));
    }

    @Test
    void byQuantityWithUntrackedStockLastInBothDirections() {
        assertEquals(List.of("AIRPODS", "DESK-1", "MBP-14", "CABLE", "XPS-13"),
                skus(search("", null, "quantity", "asc")));
        assertEquals(List.of("CABLE", "MBP-14", "DESK-1", "AIRPODS", "XPS-13"),
                skus(search("", null, "quantity", "desc")));
    }

    @Test
    void byCategoryNameWithTiesNewestFirstAndNoNameLast() {
        // Laptops holds two products: the tie-breaker (createdAt desc) puts the XPS before the MacBook.
        assertEquals(List.of("AIRPODS", "DESK-1", "XPS-13", "MBP-14", "CABLE"),
                skus(search("", null, "category", "asc")));
        assertEquals(List.of("XPS-13", "MBP-14", "DESK-1", "AIRPODS", "CABLE"),
                skus(search("", null, "category", "desc")));
    }

    @Test
    void pagesDoNotOverlap() {
        Page<Product> second = productRepository.searchAdminSorted("", null, false, ANY_CATEGORY, "EN",
                "category", "asc", PageRequest.of(1, 2));

        assertEquals(List.of("XPS-13", "MBP-14"), skus(second));
        assertEquals(5, second.getTotalElements());
        assertEquals(3, second.getTotalPages());
    }

    // ── Filters ──────────────────────────────────────────────────────────────

    @Test
    void searchFindsVariantSkusBrandsAndCategoriesToo() {
        assertEquals(List.of("AIRPODS"), skus(search("airpods-PRO", null, "createdAt", "desc")),
                "variant SKU");
        assertEquals(List.of("MBP-14"), skus(search("APPLE", null, "createdAt", "desc")), "brand name");
        assertEquals(List.of("XPS-13", "MBP-14"), skus(search("laptop", null, "createdAt", "desc")),
                "category name");
        assertEquals(List.of("CABLE"), skus(search("müxtəlif", null, "createdAt", "desc")),
                "category name in another language");
        assertEquals(List.of("CABLE"), skus(search("kabel", null, "createdAt", "desc")),
                "title in another language");
        assertEquals(List.of("MBP-14"), skus(search("mbp", null, "createdAt", "desc")), "product SKU");
        assertEquals(1, search("airpods-pro", null, "name", "asc").getTotalElements(),
                "the count agrees with the rows");
    }

    @Test
    void aSearchNeverReturnsAProductTwice() {
        // "a" is in several titles, the brand, two category names and a variant SKU of one product.
        Page<Product> page = search("a", null, "name", "asc");

        assertEquals(page.getContent().size(), Set.copyOf(skus(page)).size());
        assertEquals(page.getContent().size(), page.getTotalElements());
    }

    @Test
    void statusFilter() {
        assertEquals(List.of("DESK-1"), skus(search("", "INACTIVE", "createdAt", "desc")));
    }

    @Test
    void categoryFilterTakesTheIdsItIsGiven() {
        // The service expands a category to its subtree; here Computers + Laptops.
        UUID laptops = em.find(Product.class, macbook.getId()).getCategory().getId();
        Page<Product> page = productRepository.searchAdminSorted("", null, true,
                List.of(computers.getId(), laptops), "EN", "createdAt", "desc", PageRequest.of(0, 20));

        assertEquals(List.of("DESK-1", "XPS-13", "MBP-14"), skus(page));
        assertEquals(3, page.getTotalElements());
    }

    // ── SKU lookup ───────────────────────────────────────────────────────────

    @Test
    void skuLookupIgnoresCaseAndIncludesTrash() {
        List<Product> found = productRepository.findAllBySkuIgnoreCase("trashed");
        assertEquals(1, found.size());
        assertEquals("DELETED", found.get(0).getStatus());

        List<ProductVariant> variants = variantRepository.findAllBySkuIgnoreCaseWithProduct("airpods-pro-2");
        assertEquals(1, variants.size());
        em.clear();
        assertEquals("AIRPODS", variants.get(0).getProduct().getSku(), "the product is loaded with it");

        assertTrue(productRepository.findAllBySkuIgnoreCase("airpods-pro").isEmpty(), "exact, not substring");
    }
}
