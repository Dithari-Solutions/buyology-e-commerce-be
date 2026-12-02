package com.buyology.ecommerce.distributor.billing;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorCreditNoteRepository extends JpaRepository<DistributorCreditNote, UUID> {

    Optional<DistributorCreditNote> findBySourceAndSourceRef(DistributorCreditNote.Source source, String sourceRef);

    Optional<DistributorCreditNote> findByIdAndCompanyId(UUID id, UUID companyId);

    Optional<DistributorCreditNote> findByNumberAndCompanyId(String number, UUID companyId);

    Optional<DistributorCreditNote> findByNumber(String number);

    List<DistributorCreditNote> findByCompanyIdOrderByIssuedAtDesc(UUID companyId);

    List<DistributorCreditNote> findByIdIn(Collection<UUID> ids);

    List<DistributorCreditNote> findByTransferIdIn(Collection<UUID> transferIds);

    boolean existsByCompanyIdAndNumber(UUID companyId, String number);

    @Query("SELECT n FROM DistributorCreditNote n WHERE (:companyId IS NULL OR n.companyId = :companyId) ORDER BY n.issuedAt DESC")
    List<DistributorCreditNote> findForAdmin(@Param("companyId") UUID companyId, Pageable pageable);
}
