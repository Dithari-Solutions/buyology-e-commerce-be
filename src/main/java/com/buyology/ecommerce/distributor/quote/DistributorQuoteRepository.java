package com.buyology.ecommerce.distributor.quote;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorQuoteRepository extends JpaRepository<DistributorQuote, UUID> {

    Optional<DistributorQuote> findByIdAndCompanyId(UUID id, UUID companyId);

    Optional<DistributorQuote> findByNumberAndCompanyId(String number, UUID companyId);

    Optional<DistributorQuote> findByNumber(String number);

    List<DistributorQuote> findByCompanyIdOrderByCreatedAtDesc(UUID companyId);

    List<DistributorQuote> findByIdIn(Collection<UUID> ids);

    @Query("SELECT q FROM DistributorQuote q WHERE (:companyId IS NULL OR q.companyId = :companyId) ORDER BY q.createdAt DESC")
    List<DistributorQuote> findForAdmin(@Param("companyId") UUID companyId, Pageable pageable);
}
