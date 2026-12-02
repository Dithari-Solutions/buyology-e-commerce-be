package com.buyology.ecommerce.distributor.mdf;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface MdfEventRepository extends JpaRepository<MdfEvent, UUID> {

    List<MdfEvent> findByRequestIdInOrderByOccurredAtAsc(Collection<UUID> requestIds);
}
