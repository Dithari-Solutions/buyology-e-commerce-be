package com.buyology.ecommerce.membership.repository;

import com.buyology.ecommerce.membership.domain.CreditPaybackAttempt;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface CreditPaybackAttemptRepository extends JpaRepository<CreditPaybackAttempt, UUID> {

    Optional<CreditPaybackAttempt> findByPaymobOrderId(Long paymobOrderId);
}
