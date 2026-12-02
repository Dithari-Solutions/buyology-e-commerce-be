package com.buyology.ecommerce.distributor.programme.files;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProgrammeFileRepository extends JpaRepository<ProgrammeFile, UUID> {

    Optional<ProgrammeFile> findByIdAndCompanyId(UUID id, UUID companyId);

    List<ProgrammeFile> findByCompanyIdAndIdIn(UUID companyId, Collection<UUID> ids);

    List<ProgrammeFile> findByOwnerTypeAndOwnerIdInOrderByCreatedAtAsc(String ownerType, Collection<UUID> ownerIds);

    long countByCompanyIdAndCreatedAtAfter(UUID companyId, Instant after);

    List<ProgrammeFile> findTop200ByAttachedAtIsNullAndCreatedAtBeforeOrderByCreatedAtAsc(Instant before);
}
