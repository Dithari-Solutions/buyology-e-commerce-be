package com.buyology.ecommerce.distributor.billing;

import com.buyology.ecommerce.distributor.order.domain.DistributorPaymentMethod;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorInvoiceRepository extends JpaRepository<DistributorInvoice, UUID> {

    Optional<DistributorInvoice> findByOrderId(UUID orderId);

    List<DistributorInvoice> findByOrderIdIn(Collection<UUID> orderIds);

    Optional<DistributorInvoice> findByIdAndCompanyId(UUID id, UUID companyId);

    Optional<DistributorInvoice> findByNumberAndCompanyId(String number, UUID companyId);

    Optional<DistributorInvoice> findByNumber(String number);

    List<DistributorInvoice> findByCompanyIdOrderByIssuedAtDesc(UUID companyId);

    List<DistributorInvoice> findByCompanyIdAndNumberIn(UUID companyId, Collection<String> numbers);

    List<DistributorInvoice> findByCompanyIdAndIdIn(UUID companyId, Collection<UUID> ids);

    List<DistributorInvoice> findByCompanyIdAndStatus(UUID companyId, DistributorInvoice.Status status);

    List<DistributorInvoice> findByCompanyIdAndStatusAndPaymentMethod(UUID companyId, DistributorInvoice.Status status,
                                                                     DistributorPaymentMethod method);

    @Query("SELECT i FROM DistributorInvoice i WHERE (:companyId IS NULL OR i.companyId = :companyId) "
            + "AND (:status IS NULL OR i.status = :status) ORDER BY i.issuedAt DESC")
    List<DistributorInvoice> findForAdmin(@Param("companyId") UUID companyId,
                                          @Param("status") DistributorInvoice.Status status, Pageable pageable);
}
