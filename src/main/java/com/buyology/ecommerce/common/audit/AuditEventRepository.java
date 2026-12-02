package com.buyology.ecommerce.common.audit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public interface AuditEventRepository extends JpaRepository<AuditEvent, UUID> {

    Page<AuditEvent> findByActorIdOrderByCreatedAtDesc(UUID actorId, Pageable pageable);

    Page<AuditEvent> findByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, String entityId, Pageable pageable);

    Page<AuditEvent> findByActionOrderByCreatedAtDesc(String action, Pageable pageable);

    /**
     * The monitor feed's page: oldest first, strictly after the cursor {@code (after, afterId)}.
     *
     * <p>{@code created_at >= :after} comes first so the scan is a range on {@code idx_ae_created}; the
     * second condition only drops the rows at the cursor's own instant that were already sent. Native,
     * because ids are compared as Postgres orders uuid values, the same order as the {@code ORDER BY}.
     */
    @Query(value = "SELECT * FROM audit_events WHERE created_at >= :after "
            + "AND (created_at > :after OR id > :afterId) ORDER BY created_at, id LIMIT :limit",
            nativeQuery = true)
    List<AuditEvent> findMonitorPageAfter(@Param("after") Instant after,
                                          @Param("afterId") UUID afterId,
                                          @Param("limit") int limit);

    /** The monitor feed's first page, from the oldest event kept. */
    @Query(value = "SELECT * FROM audit_events ORDER BY created_at, id LIMIT :limit", nativeQuery = true)
    List<AuditEvent> findMonitorPageFromStart(@Param("limit") int limit);
}
