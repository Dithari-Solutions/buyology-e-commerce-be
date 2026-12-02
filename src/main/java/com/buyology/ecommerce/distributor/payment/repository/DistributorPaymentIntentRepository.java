package com.buyology.ecommerce.distributor.payment.repository;

import com.buyology.ecommerce.distributor.payment.domain.DistributorPaymentIntent;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorPaymentIntentRepository extends JpaRepository<DistributorPaymentIntent, UUID> {

    Optional<DistributorPaymentIntent> findByStripePaymentIntentId(String stripePaymentIntentId);

    Optional<DistributorPaymentIntent> findByStripePaymentIntentIdAndCompanyId(String stripePaymentIntentId, UUID companyId);

    List<DistributorPaymentIntent> findByCompanyIdOrderByCreatedAtDesc(UUID companyId, Pageable pageable);

    List<DistributorPaymentIntent> findByOrderId(UUID orderId);

    /** Intents of a company not yet succeeded or canceled that pay any of these invoices. */
    @Query("SELECT DISTINCT p FROM DistributorPaymentIntent p JOIN p.invoiceIds inv "
            + "WHERE p.companyId = :companyId AND p.status NOT IN :finished AND inv IN :invoiceIds")
    List<DistributorPaymentIntent> findUnfinishedForInvoices(@Param("companyId") UUID companyId,
                                                             @Param("invoiceIds") Collection<UUID> invoiceIds,
                                                             @Param("finished") Collection<String> finished);

    @Query("SELECT p FROM DistributorPaymentIntent p WHERE (:companyId IS NULL OR p.companyId = :companyId) "
            + "ORDER BY p.createdAt DESC")
    List<DistributorPaymentIntent> findForAdmin(@Param("companyId") UUID companyId, Pageable pageable);
}
