package com.buyology.ecommerce.distributor.returns;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorReturnPhotoRepository extends JpaRepository<DistributorReturnPhoto, UUID> {

    List<DistributorReturnPhoto> findByCompanyIdAndIdIn(UUID companyId, Collection<UUID> ids);

    List<DistributorReturnPhoto> findByReturnIdInOrderByCreatedAtAsc(Collection<UUID> returnIds);

    Optional<DistributorReturnPhoto> findByIdAndReturnId(UUID id, UUID returnId);
}
