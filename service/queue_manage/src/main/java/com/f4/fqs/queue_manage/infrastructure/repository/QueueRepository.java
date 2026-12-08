package com.f4.fqs.queue_manage.infrastructure.repository;

import com.f4.fqs.queue_manage.domain.model.Queue;
import org.springframework.data.jpa.repository.JpaRepository;

import com.f4.fqs.commons.domain.queue.QueueStatus;

import java.util.Collection;
import java.util.List;

public interface QueueRepository extends JpaRepository<Queue, Long> {

    List<Queue> findByTenantIdOrderByIdDesc(Long tenantId);

    /** Redis 복구 대상: 아직 끝나지 않은 큐 */
    List<Queue> findByStatusIn(Collection<QueueStatus> statuses);
}
