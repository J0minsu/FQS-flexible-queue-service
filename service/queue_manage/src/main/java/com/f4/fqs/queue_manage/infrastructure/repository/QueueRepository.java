package com.f4.fqs.queue_manage.infrastructure.repository;

import com.f4.fqs.queue_manage.domain.model.Queue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.f4.fqs.commons.domain.queue.QueueStatus;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

public interface QueueRepository extends JpaRepository<Queue, Long> {

    List<Queue> findByTenantIdOrderByIdDesc(Long tenantId);

    /** Redis 복구 대상: 아직 끝나지 않은 큐 */
    List<Queue> findByStatusIn(Collection<QueueStatus> statuses);

    // ---- 예약 스케줄러(D2). 예약과 큐는 queueId 로만 이어져 있어서 theta join 으로 묶어요. ----

    /** 시작 시각이 지났고 아직 종료 전인 RESERVED 큐 */
    @Query("select q from Queue q, Reservation r where r.queueId = q.id and r.status = com.f4.fqs.queue_manage.domain.reservation.ReservationStatus.CONFIRMED "
            + "and q.status = com.f4.fqs.commons.domain.queue.QueueStatus.RESERVED "
            + "and r.startAtUtc <= :now and r.endAtUtc > :now")
    List<Queue> findQueuesToActivate(@Param("now") LocalDateTime now);

    /** 입장 마감 시각이 지난 ACTIVE 큐 */
    @Query("select q from Queue q, Reservation r where r.queueId = q.id and r.status = com.f4.fqs.queue_manage.domain.reservation.ReservationStatus.CONFIRMED "
            + "and q.status = com.f4.fqs.commons.domain.queue.QueueStatus.ACTIVE "
            + "and r.admissionCloseAtUtc <= :now")
    List<Queue> findQueuesToClose(@Param("now") LocalDateTime now);

    /** 종료 시각이 지났는데 아직 끝나지 않은 예약 큐 */
    @Query("select q from Queue q, Reservation r where r.queueId = q.id and r.status = com.f4.fqs.queue_manage.domain.reservation.ReservationStatus.CONFIRMED "
            + "and q.status in :statuses and r.endAtUtc <= :now")
    List<Queue> findQueuesToEnd(@Param("statuses") Collection<QueueStatus> statuses, @Param("now") LocalDateTime now);

    /**
     * 상태가 from 일 때만 to 로 바꿔요. 바뀐 행 수(0 또는 1)를 돌려줘요.
     * queue_manage 가 여러 대여도 한 대만 1 을 받아서, Redis 갱신과 이벤트 발행이 한 번만 일어나요.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Queue q set q.status = :to, q.endedAt = :endedAt where q.id = :id and q.status = :from")
    int transition(@Param("id") Long id, @Param("from") QueueStatus from, @Param("to") QueueStatus to,
                   @Param("endedAt") LocalDateTime endedAt);
}
