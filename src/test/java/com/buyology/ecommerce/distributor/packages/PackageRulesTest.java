package com.buyology.ecommerce.distributor.packages;

import com.buyology.ecommerce.distributor.catalog.DistributorCatalogItem;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/** When a package can be bought: published, in its window, offered to the company, stock covering it. */
class PackageRulesTest {

    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");
    private static final UUID COMPANY = UUID.randomUUID();
    private static final Predicate<DistributorCatalogItem> SELLABLE = item -> !item.isErpDisabled();

    private static DistributorPackage published() {
        DistributorPackage pkg = new DistributorPackage();
        pkg.setId(UUID.randomUUID());
        pkg.setStatus(DistributorPackage.Status.PUBLISHED);
        return pkg;
    }

    private static DistributorCatalogItem item(String code) {
        DistributorCatalogItem item = new DistributorCatalogItem();
        item.setItemCode(code);
        return item;
    }

    private static final List<DistributorPackageLine> LINES = List.of(
            new DistributorPackageLine(null, "LAPTOP", 2, 0),
            new DistributorPackageLine(null, "MOUSE", 4, 1));
    private static final Map<String, DistributorCatalogItem> ITEMS = Map.of("LAPTOP", item("LAPTOP"), "MOUSE", item("MOUSE"));

    @Test
    void stockIsTheScarcestLine() {
        // 10 laptops cover 5 packages, 9 mice cover 2: two packages.
        assertThat(PackageRules.stock(LINES, ITEMS, Map.of("LAPTOP", 10, "MOUSE", 9), SELLABLE)).isEqualTo(2);
        assertThat(PackageRules.stock(LINES, ITEMS, Map.of("LAPTOP", 1, "MOUSE", 100), SELLABLE)).isZero();
    }

    @Test
    void aBuyablePackage() {
        PackageRules.Availability a = PackageRules.evaluate(published(), LINES, ITEMS, Map.of("LAPTOP", 10, "MOUSE", 40),
                SELLABLE, COMPANY, "IND", 0, NOW);
        assertThat(a.buyable()).isTrue();
        assertThat(a.stock()).isEqualTo(5);
        assertThat(a.maxOrderable()).isEqualTo(5);
    }

    @Test
    void draftsAndArchivesAreNotOffered() {
        DistributorPackage draft = published();
        draft.setStatus(DistributorPackage.Status.DRAFT);
        assertThat(PackageRules.offerProblem(draft, COMPANY, "IND", NOW)).isEqualTo(PackageRules.Reason.NOT_PUBLISHED);
        draft.setStatus(DistributorPackage.Status.ARCHIVED);
        assertThat(PackageRules.offerProblem(draft, COMPANY, "IND", NOW)).isEqualTo(PackageRules.Reason.NOT_PUBLISHED);
    }

    @Test
    void theWindowIsHonoured() {
        DistributorPackage pkg = published();
        pkg.setAvailableFrom(NOW.plus(Duration.ofDays(1)));
        assertThat(PackageRules.offerProblem(pkg, COMPANY, "IND", NOW)).isEqualTo(PackageRules.Reason.NOT_STARTED);
        pkg.setAvailableFrom(NOW.minus(Duration.ofDays(2)));
        pkg.setAvailableUntil(NOW.minus(Duration.ofDays(1)));
        assertThat(PackageRules.offerProblem(pkg, COMPANY, "IND", NOW)).isEqualTo(PackageRules.Reason.ENDED);
        pkg.setAvailableUntil(NOW.plus(Duration.ofDays(1)));
        assertThat(PackageRules.offerProblem(pkg, COMPANY, "IND", NOW)).isNull();
    }

    @Test
    void eligibilityByCompanyOrCountry() {
        DistributorPackage pkg = published();
        assertThat(PackageRules.eligible(pkg, COMPANY, "IND")).as("both lists empty = everyone").isTrue();

        pkg.setCompanyIds(Set.of(UUID.randomUUID()));
        assertThat(PackageRules.eligible(pkg, COMPANY, "IND")).isFalse();
        pkg.setCompanyIds(Set.of(COMPANY));
        assertThat(PackageRules.eligible(pkg, COMPANY, "IND")).isTrue();

        pkg.setCompanyIds(Set.of());
        pkg.setCountryCodes(Set.of("IND"));
        assertThat(PackageRules.eligible(pkg, COMPANY, "IN")).as("alpha-2 and alpha-3 are one country").isTrue();
        assertThat(PackageRules.eligible(pkg, COMPANY, "SAU")).isFalse();
        assertThat(PackageRules.offerProblem(pkg, COMPANY, "SAU", NOW)).isEqualTo(PackageRules.Reason.NOT_OFFERED);
    }

    @Test
    void outOfStockAndLimitReached() {
        PackageRules.Availability empty = PackageRules.evaluate(published(), LINES, ITEMS, Map.of("LAPTOP", 1, "MOUSE", 1),
                SELLABLE, COMPANY, "IND", 0, NOW);
        assertThat(empty.reason()).isEqualTo(PackageRules.Reason.OUT_OF_STOCK);

        DistributorPackage limited = published();
        limited.setMaxPerDistributor(3);
        PackageRules.Availability twoLeft = PackageRules.evaluate(limited, LINES, ITEMS, Map.of("LAPTOP", 100, "MOUSE", 100),
                SELLABLE, COMPANY, "IND", 1, NOW);
        assertThat(twoLeft.buyable()).isTrue();
        assertThat(twoLeft.remaining()).isEqualTo(2);
        assertThat(twoLeft.maxOrderable()).isEqualTo(2);

        PackageRules.Availability none = PackageRules.evaluate(limited, LINES, ITEMS, Map.of("LAPTOP", 100, "MOUSE", 100),
                SELLABLE, COMPANY, "IND", 3, NOW);
        assertThat(none.reason()).isEqualTo(PackageRules.Reason.LIMIT_REACHED);
        assertThat(none.maxOrderable()).isZero();
    }

    @Test
    void aMissingOrDisabledItemMakesThePackageUnavailable() {
        DistributorCatalogItem disabled = item("MOUSE");
        disabled.setErpDisabled(true);
        PackageRules.Availability a = PackageRules.evaluate(published(), LINES, Map.of("LAPTOP", item("LAPTOP"), "MOUSE", disabled),
                Map.of("LAPTOP", 100, "MOUSE", 100), SELLABLE, COMPANY, "IND", 0, NOW);
        assertThat(a.reason()).isEqualTo(PackageRules.Reason.ITEM_UNAVAILABLE);
        assertThat(PackageRules.evaluate(published(), LINES, Map.of("LAPTOP", item("LAPTOP")), Map.of("LAPTOP", 100),
                SELLABLE, COMPANY, "IND", 0, NOW).reason()).isEqualTo(PackageRules.Reason.ITEM_UNAVAILABLE);
        assertThat(PackageRules.evaluate(published(), List.of(), ITEMS, Map.of(), SELLABLE, COMPANY, "IND", 0, NOW).reason())
                .isEqualTo(PackageRules.Reason.ITEM_UNAVAILABLE);
    }
}
