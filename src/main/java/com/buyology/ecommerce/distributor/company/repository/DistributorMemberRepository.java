package com.buyology.ecommerce.distributor.company.repository;

import com.buyology.ecommerce.distributor.company.domain.DistributorMember;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DistributorMemberRepository extends JpaRepository<DistributorMember, UUID> {

    Optional<DistributorMember> findByUserId(UUID userId);

    Optional<DistributorMember> findByEmailIgnoreCase(String email);

    Optional<DistributorMember> findByIdAndCompanyId(UUID id, UUID companyId);

    List<DistributorMember> findByCompanyIdOrderByCreatedAtAsc(UUID companyId);

    List<DistributorMember> findByCompanyIdAndStatusAndRoleIn(UUID companyId, DistributorMember.Status status,
                                                              Collection<DistributorMember.Role> roles);

    long countByCompanyIdAndRoleAndStatus(UUID companyId, DistributorMember.Role role, DistributorMember.Status status);

    long countByCompanyId(UUID companyId);

    List<DistributorMember> findByIdIn(Collection<UUID> ids);
}
