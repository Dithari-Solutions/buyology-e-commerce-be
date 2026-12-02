package com.buyology.ecommerce.distributor.catalog;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorCatalogItemRepository extends JpaRepository<DistributorCatalogItem, UUID> {

    Optional<DistributorCatalogItem> findByItemCode(String itemCode);

    List<DistributorCatalogItem> findByItemCodeIn(Collection<String> itemCodes);

    List<DistributorCatalogItem> findByIdIn(Collection<UUID> ids);

    /** What distributors may see: not hidden, not disabled or removed in ERPNext. Prices are checked in code. */
    @Query("SELECT i FROM DistributorCatalogItem i WHERE i.hidden = false AND i.erpDisabled = false "
            + "AND i.removedFromErp = false ORDER BY i.name ASC")
    List<DistributorCatalogItem> findListed();

    /** {@code itemGroup} and {@code brand} are lower case, or null for any. */
    @Query("SELECT i FROM DistributorCatalogItem i WHERE (:hidden IS NULL OR i.hidden = :hidden) "
            + "AND (:itemGroup IS NULL OR LOWER(i.itemGroup) = :itemGroup) AND (:brand IS NULL OR LOWER(i.brand) = :brand) "
            + "ORDER BY i.name ASC")
    Page<DistributorCatalogItem> findForAdmin(@Param("hidden") Boolean hidden, @Param("itemGroup") String itemGroup,
                                              @Param("brand") String brand, Pageable pageable);

    @Query("SELECT i FROM DistributorCatalogItem i WHERE (:hidden IS NULL OR i.hidden = :hidden) "
            + "AND (:itemGroup IS NULL OR LOWER(i.itemGroup) = :itemGroup) AND (:brand IS NULL OR LOWER(i.brand) = :brand) "
            + "AND (LOWER(i.name) LIKE :pattern OR LOWER(i.itemCode) LIKE :pattern) ORDER BY i.name ASC")
    Page<DistributorCatalogItem> searchForAdmin(@Param("hidden") Boolean hidden, @Param("itemGroup") String itemGroup,
                                                @Param("brand") String brand, @Param("pattern") String pattern,
                                                Pageable pageable);

    @Query("SELECT DISTINCT i.itemGroup FROM DistributorCatalogItem i WHERE i.itemGroup IS NOT NULL ORDER BY i.itemGroup")
    List<String> findItemGroups();

    @Query("SELECT DISTINCT i.brand FROM DistributorCatalogItem i WHERE i.brand IS NOT NULL ORDER BY i.brand")
    List<String> findBrands();

    /** Items a complete sync did not see this time are gone from ERPNext. */
    @Modifying
    @Query("UPDATE DistributorCatalogItem i SET i.removedFromErp = true, i.updatedAt = :now "
            + "WHERE i.removedFromErp = false AND (i.lastSeenAt IS NULL OR i.lastSeenAt < :runStartedAt)")
    int markRemovedNotSeenSince(@Param("runStartedAt") Instant runStartedAt, @Param("now") Instant now);
}
