package com.buyology.ecommerce.distributor.support;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorSupportTicketRepository extends JpaRepository<SupportTicket, UUID> {

    Optional<SupportTicket> findByNumber(String number);

    List<SupportTicket> findByCompanyIdOrderByUpdatedAtDesc(UUID companyId);

    List<SupportTicket> findByStatusAndResolvedAtBefore(SupportTicket.Status status, Instant before);

    List<SupportTicket> findByStatusIn(Collection<SupportTicket.Status> statuses);

    long countByCompanyIdAndCreatedAtAfter(UUID companyId, Instant after);

    @Query("SELECT t FROM DistributorSupportTicket t WHERE (:companyId IS NULL OR t.companyId = :companyId) "
            + "AND (:status IS NULL OR t.status = :status) AND (:priority IS NULL OR t.priority = :priority) "
            + "ORDER BY t.updatedAt DESC")
    List<SupportTicket> findForAdmin(@Param("companyId") UUID companyId, @Param("status") SupportTicket.Status status,
                                     @Param("priority") SupportTicket.Priority priority);
}
