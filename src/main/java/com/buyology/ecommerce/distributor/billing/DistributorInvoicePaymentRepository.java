package com.buyology.ecommerce.distributor.billing;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface DistributorInvoicePaymentRepository extends JpaRepository<DistributorInvoicePayment, UUID> {

    List<DistributorInvoicePayment> findByInvoiceIdInOrderByPaidAtAsc(Collection<UUID> invoiceIds);

    List<DistributorInvoicePayment> findByInvoiceIdOrderByPaidAtAsc(UUID invoiceId);

    boolean existsByInvoiceIdAndTransferId(UUID invoiceId, UUID transferId);

    boolean existsByInvoiceIdAndStripePaymentIntentId(UUID invoiceId, String stripePaymentIntentId);

    boolean existsByInvoiceIdAndCreditNoteId(UUID invoiceId, UUID creditNoteId);

    /** What each credit note paid, oldest first (a credit note's applications). */
    List<DistributorInvoicePayment> findByCreditNoteIdInOrderByPaidAtAsc(Collection<UUID> creditNoteIds);
}
