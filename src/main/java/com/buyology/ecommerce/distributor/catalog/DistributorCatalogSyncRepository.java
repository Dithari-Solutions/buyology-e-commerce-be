package com.buyology.ecommerce.distributor.catalog;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface DistributorCatalogSyncRepository extends JpaRepository<DistributorCatalogSync, UUID> {

    /**
     * Claims the single RUNNING slot. The partial unique index on RUNNING rows makes a second claim a
     * no-op (0) rather than an error, so the server that loses the race simply skips this round.
     */
    @Modifying
    @Query(value = """
            INSERT INTO distributor_catalog_syncs
                (id, trigger_type, status, started_at, items_seen, items_created, items_updated, items_removed, triggered_by)
            VALUES (:id, :trigger, 'RUNNING', :startedAt, 0, 0, 0, 0, :triggeredBy)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int claim(@Param("id") UUID id, @Param("trigger") String trigger, @Param("startedAt") Instant startedAt,
              @Param("triggeredBy") UUID triggeredBy);

    /** Frees the slot held by a run whose server died mid-sync. */
    @Modifying
    @Query("UPDATE DistributorCatalogSync s SET s.status = :failed, s.finishedAt = :now, s.error = :reason "
            + "WHERE s.status = :running AND s.startedAt < :before")
    int failAbandoned(@Param("before") Instant before, @Param("now") Instant now,
                      @Param("failed") DistributorCatalogSync.Status failed,
                      @Param("running") DistributorCatalogSync.Status running,
                      @Param("reason") String reason);

    default int failAbandoned(Instant before, Instant now) {
        return failAbandoned(before, now, DistributorCatalogSync.Status.FAILED, DistributorCatalogSync.Status.RUNNING,
                "Abandoned: the server running it stopped");
    }

    @Query("SELECT s FROM DistributorCatalogSync s ORDER BY s.startedAt DESC")
    List<DistributorCatalogSync> findRecent(Pageable pageable);
}
