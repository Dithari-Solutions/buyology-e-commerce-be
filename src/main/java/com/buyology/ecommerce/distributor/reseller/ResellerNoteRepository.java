package com.buyology.ecommerce.distributor.reseller;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ResellerNoteRepository extends JpaRepository<ResellerNote, UUID> {

    List<ResellerNote> findByResellerIdOrderByCreatedAtDesc(UUID resellerId);
}
