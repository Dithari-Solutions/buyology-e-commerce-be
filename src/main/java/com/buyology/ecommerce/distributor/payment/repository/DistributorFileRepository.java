package com.buyology.ecommerce.distributor.payment.repository;

import com.buyology.ecommerce.distributor.payment.domain.DistributorFile;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorFileRepository extends JpaRepository<DistributorFile, UUID> {

    Optional<DistributorFile> findByIdAndCompanyId(UUID id, UUID companyId);

    List<DistributorFile> findByCompanyIdAndIdIn(UUID companyId, Collection<UUID> ids);

    List<DistributorFile> findByTransferIdOrderByCreatedAtAsc(UUID transferId);

    List<DistributorFile> findByTransferIdInOrderByCreatedAtAsc(Collection<UUID> transferIds);
}
