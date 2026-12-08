package com.f4.fqs.queue_manage.infrastructure.repository;

import com.f4.fqs.queue_manage.domain.model.Queue;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface QueueRepository extends JpaRepository<Queue, Long> {

    List<Queue> findByTenantIdOrderByIdDesc(Long tenantId);
}
