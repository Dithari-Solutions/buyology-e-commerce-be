package com.buyology.ecommerce.product.service;

import com.buyology.ecommerce.common.enums.Language;
import com.buyology.ecommerce.common.enums.SpecUnit;
import com.buyology.ecommerce.product.domain.GlobalSpecGroup;
import com.buyology.ecommerce.product.domain.GlobalSpecGroupTranslation;
import com.buyology.ecommerce.product.domain.GlobalSpecOption;
import com.buyology.ecommerce.product.domain.GlobalSpecOptionTranslation;
import com.buyology.ecommerce.product.domain.Product;
import com.buyology.ecommerce.product.domain.ProductCategory;
import com.buyology.ecommerce.product.domain.ProductSpecGroup;
import com.buyology.ecommerce.product.domain.ProductSpecOption;
import com.buyology.ecommerce.product.domain.ProductSpecOptionTranslation;
import com.buyology.ecommerce.product.domain.ProductVariant;
import com.buyology.ecommerce.product.domain.ProductVariantOption;
import com.buyology.ecommerce.product.dto.GlobalSpecGroupResponse;
import com.buyology.ecommerce.product.dto.MergeSpecOptionsRequest;
import com.buyology.ecommerce.supplier.domain.SupplierProductChangeRequest;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The spec-option merge against a real Postgres, with the real foreign keys and the
 * (variant_id, option_id) unique constraint: the statements have to land in an order the database
 * accepts, and the result has to be exactly one link per variant and one copy per product.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@Testcontainers
@Import(GlobalSpecService.class)
class GlobalSpecOptionMergeIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:15-alpine");

    @Autowired
    private GlobalSpecService service;

    @Autowired
    private EntityManager em;

    private GlobalSpecOption option(GlobalSpecGroup group, SpecUnit unit, int order, String valueEn) {
        GlobalSpecOption o = new GlobalSpecOption(group, unit, order);
        em.persist(o);
        em.persist(new GlobalSpecOptionTranslation(o, Language.EN, valueEn));
        em.persist(new GlobalSpecOptionTranslation(o, Language.AZ, valueEn));
        return o;
    }

    private Product product(ProductCategory category) {
        Product p = new Product(category, null, Product.ProductType.SIMPLE, false, null,
                "SKU-" + UUID.randomUUID(), "ACTIVE", Product.AvailabilityStatus.IN_STOCK, false, false);
        em.persist(p);
        return p;
    }

    private ProductSpecGroup productGroup(Product p, GlobalSpecGroup ram) {
        ProductSpecGroup g = new ProductSpecGroup(p, ram, "ram");
        em.persist(g);
        return g;
    }

    private ProductSpecOption copy(ProductSpecGroup group, GlobalSpecOption global, String value) {
        ProductSpecOption o = new ProductSpecOption(group, global, value, global.getUnit());
        em.persist(o);
        return o;
    }

    private ProductVariant variant(Product p, ProductSpecOption... picks) {
        ProductVariant v = new ProductVariant(p, "V-" + UUID.randomUUID());
        em.persist(v);
        for (ProductSpecOption pick : picks) {
            em.persist(new ProductVariantOption(v, pick));
        }
        return v;
    }

    private Set<UUID> optionIdsOf(ProductVariant v) {
        return em.createQuery("SELECT l.option.id FROM ProductVariantOption l WHERE l.variant.id = :v", UUID.class)
                .setParameter("v", v.getId()).getResultList().stream().collect(Collectors.toSet());
    }

    @Test
    void referencesMoveDuplicatesFoldAndTheMergedOptionsGo() {
        ProductCategory category = new ProductCategory(null, "ACTIVE");
        em.persist(category);
        GlobalSpecGroup ram = new GlobalSpecGroup("ram-" + UUID.randomUUID());
        em.persist(ram);
        em.persist(new GlobalSpecGroupTranslation(ram, "EN", "RAM"));
        GlobalSpecOption keep = option(ram, SpecUnit.GB, 0, "16 GB");
        GlobalSpecOption m1 = option(ram, null, 1, "16GB");
        GlobalSpecOption m2 = option(ram, SpecUnit.GB, 2, "16 gb");
        GlobalSpecOption eight = option(ram, SpecUnit.GB, 3, "8 GB");

        // Product 1 already has the kept option and a merged one; both variants pick among them.
        Product p1 = product(category);
        ProductSpecGroup g1 = productGroup(p1, ram);
        ProductSpecOption a = copy(g1, keep, "16 GB");
        ProductSpecOption b = copy(g1, m1, "16GB");
        em.persist(new ProductSpecOptionTranslation(b, Language.EN, "16GB"));
        ProductVariant v1 = variant(p1, a, b);
        ProductVariant v2 = variant(p1, b);

        // Product 2 has two merged options and no kept one.
        Product p2 = product(category);
        ProductSpecGroup g2 = productGroup(p2, ram);
        ProductSpecOption c = copy(g2, m1, "16GB");
        ProductSpecOption d = copy(g2, m2, "16 gb");
        ProductSpecOption c8 = copy(g2, eight, "8 GB");
        ProductVariant v3 = variant(p2, c, d);
        ProductVariant v4 = variant(p2, c8);

        SupplierProductChangeRequest pending = new SupplierProductChangeRequest();
        pending.setProductId(p2.getId());
        pending.setSupplierId(UUID.randomUUID());
        pending.setAction(SupplierProductChangeRequest.Action.EDIT);
        pending.setPayload("{\"specs\":[{\"options\":[{\"globalOptionId\":\"" + m2.getId() + "\"}]}]}");
        em.persist(pending);
        em.flush();

        GlobalSpecGroupResponse group = service
                .mergeOptions(ram.getId(), new MergeSpecOptionsRequest(keep.getId(), List.of(m1.getId(), m2.getId())))
                .getBody().getData();
        em.flush();
        em.clear();

        // The library: the kept option and the untouched one.
        assertEquals(List.of(keep.getId(), eight.getId()),
                group.getOptions().stream().map(GlobalSpecGroupResponse.OptionDto::getId).toList());
        assertNull(em.find(GlobalSpecOption.class, m1.getId()));
        assertNull(em.find(GlobalSpecOption.class, m2.getId()));
        assertEquals(0L, em.createQuery("SELECT COUNT(t) FROM GlobalSpecOptionTranslation t WHERE t.option.id IN :ids",
                Long.class).setParameter("ids", List.of(m1.getId(), m2.getId())).getSingleResult());

        // Product 1 keeps one copy, on the kept option; its duplicate and that copy's translation are gone.
        assertNotNull(em.find(ProductSpecOption.class, a.getId()));
        assertNull(em.find(ProductSpecOption.class, b.getId()));
        assertEquals(0L, em.createQuery("SELECT COUNT(t) FROM ProductSpecOptionTranslation t WHERE t.option.id = :id",
                Long.class).setParameter("id", b.getId()).getSingleResult());
        assertEquals(Set.of(a.getId()), optionIdsOf(v1), "one link, not two to the same option");
        assertEquals(Set.of(a.getId()), optionIdsOf(v2), "moved to the surviving copy");

        // Product 2: its first copy survives, now on the kept option with the kept value; the 8 GB copy
        // is untouched.
        ProductSpecOption survivor = em.find(ProductSpecOption.class, c.getId());
        assertEquals(keep.getId(), survivor.getGlobalSpecOption().getId());
        assertEquals("16 GB", survivor.getValue());
        assertEquals(SpecUnit.GB, survivor.getUnit());
        assertNull(em.find(ProductSpecOption.class, d.getId()));
        assertEquals(Set.of(c.getId()), optionIdsOf(v3));
        assertEquals(Set.of(c8.getId()), optionIdsOf(v4));
        assertEquals(eight.getId(), em.find(ProductSpecOption.class, c8.getId()).getGlobalSpecOption().getId());

        // A pending supplier edit naming a merged option now names the kept one.
        String payload = em.find(SupplierProductChangeRequest.class, pending.getId()).getPayload();
        assertTrue(payload.contains(keep.getId().toString()), payload);
        assertFalse(payload.contains(m2.getId().toString()), payload);
    }
}
