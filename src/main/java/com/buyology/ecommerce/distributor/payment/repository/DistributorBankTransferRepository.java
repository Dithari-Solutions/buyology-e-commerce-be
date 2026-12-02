package com.buyology.ecommerce.distributor.payment.repository;

import com.buyology.ecommerce.distributor.payment.domain.DistributorBankTransfer;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorBankTransferRepository extends JpaRepository<DistributorBankTransfer, UUID> {

    Optional<DistributorBankTransfer> findByIdAndCompanyId(UUID id, UUID companyId);

    Optional<DistributorBankTransfer> findByNumberAndCompanyId(String number, UUID companyId);

    Optional<DistributorBankTransfer> findByNumber(String number);

    List<DistributorBankTransfer> findByCompanyIdOrderBySubmittedAtDesc(UUID companyId);

    List<DistributorBankTransfer> findByCompanyIdAndStatusOrderBySubmittedAtDesc(UUID companyId,
                                                                                 DistributorBankTransfer.Status status);

    List<DistributorBankTransfer> findByIdIn(Collection<UUID> ids);

    /** An earlier transfer of the same company with the same bank reference, for the reviewer's flag. */
    Optional<DistributorBankTransfer> findFirstByCompanyIdAndBankReferenceNormalizedAndStatusNotOrderBySubmittedAtAsc(
            UUID companyId, String bankReferenceNormalized, DistributorBankTransfer.Status status);

    @Query("SELECT t FROM DistributorBankTransfer t WHERE (:companyId IS NULL OR t.companyId = :companyId) "
            + "AND (:status IS NULL OR t.status = :status) ORDER BY t.submittedAt DESC")
    List<DistributorBankTransfer> findForAdmin(@Param("companyId") UUID companyId,
                                               @Param("status") DistributorBankTransfer.Status status,
                                               Pageable pageable);
}
