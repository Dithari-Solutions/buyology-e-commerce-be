package com.buyology.ecommerce.activity.repository;

import com.buyology.ecommerce.activity.domain.ActivityEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.UUID;

public interface ActivityEventRepository extends JpaRepository<ActivityEvent, UUID>, JpaSpecificationExecutor<ActivityEvent> {
}
