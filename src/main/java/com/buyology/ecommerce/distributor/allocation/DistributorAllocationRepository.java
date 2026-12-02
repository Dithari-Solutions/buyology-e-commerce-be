package com.buyology.ecommerce.distributor.allocation;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorAllocationRepository extends JpaRepository<DistributorAllocation, UUID> {

    Optional<DistributorAllocation> findByIdAndCompanyId(UUID id, UUID companyId);

    Optional<DistributorAllocation> findByNumberAndCompanyId(String number, UUID companyId);

    Optional<DistributorAllocation> findByNumber(String number);

    List<DistributorAllocation> findByCompanyIdOrderByCreatedAtDesc(UUID companyId);

    List<DistributorAllocation> findByIdIn(Collection<UUID> ids);

    /**
     * Units still held per item code by allocations that are active and not past their day:
     * {@code [itemCode, sum(allocated - ordered - released)]}. These leave the general catalog stock.
     */
    @Query("SELECT a.itemCode, SUM(a.allocatedUnits - a.orderedUnits - a.releasedUnits) FROM DistributorAllocation a "
            + "WHERE a.status = :active AND a.reservedUntil >= :today AND a.itemCode IN :itemCodes GROUP BY a.itemCode")
    List<Object[]> heldUnits(@Param("itemCodes") Collection<String> itemCodes, @Param("today") LocalDate today,
                             @Param("active") DistributorAllocation.Status active);

    /** The status is bound, not written as a nested-enum literal (Hibernate parses those inconsistently). */
    default List<Object[]> heldUnits(Collection<String> itemCodes, LocalDate today) {
        return heldUnits(itemCodes, today, DistributorAllocation.Status.ACTIVE);
    }

    /** Active allocations whose last day has passed: the expiry job ends them. */
    @Query("SELECT a FROM DistributorAllocation a WHERE a.status = :active AND a.reservedUntil < :today")
    List<DistributorAllocation> findLapsed(@Param("today") LocalDate today, @Param("active") DistributorAllocation.Status active);

    default List<DistributorAllocation> findLapsed(LocalDate today) {
        return findLapsed(today, DistributorAllocation.Status.ACTIVE);
    }

    @Query("SELECT a FROM DistributorAllocation a WHERE (:companyId IS NULL OR a.companyId = :companyId) "
            + "ORDER BY a.createdAt DESC")
    List<DistributorAllocation> findForAdmin(@Param("companyId") UUID companyId, Pageable pageable);
}
