package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.infrastructure.redis.QueueRedisRegistry;
import com.f4.fqs.queue_manage.infrastructure.repository.QueueRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;

/**
 * 예약 큐의 시간 기반 상태 전이 (백로그 D2).
 * <pre>
 * 시작 시각        RESERVED → ACTIVE    (Redis 상태 갱신 + START_QUEUE 이벤트)
 * 입장 마감 시각   ACTIVE   → CLOSING   (새 진입은 막고 남은 대기자는 입장 처리 가능)
 * 종료 시각        * → ENDED           (secret 삭제, 대기열 키 만료 예약 + END_QUEUE 이벤트, 연장 없음)
 * </pre>
 * 한 번 돌 때 종료 → 시작 → 마감 순서로 처리해요. 스케줄러가 한동안 멈췄다가 늦게 돌아도
 * 이미 끝난 예약을 열지 않고, 마감이 지난 예약은 같은 회차에 ACTIVE 를 거쳐 CLOSING 까지 가요.
 * <p>
 * 전이는 DB 의 조건부 UPDATE({@link QueueRepository#transition})로 해요. 이긴 인스턴스만 Redis 와 Kafka 를 건드려요.
 * 큐 하나가 실패해도(예: Redis 일시 장애) 나머지는 계속 처리하고, 실패한 큐는 다음 회차에 다시 잡혀요.
 * (DB 는 바뀌고 Redis 만 실패한 경우는 Redis 복구 경로가 DB 기준으로 meta 를 다시 쓰면서 맞춰져요.)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReservationScheduler {

    private static final EnumSet<QueueStatus> NOT_ENDED =
            EnumSet.of(QueueStatus.RESERVED, QueueStatus.ACTIVE, QueueStatus.CLOSING);

    private final QueueRepository queueRepository;
    private final QueueRedisRegistry redisRegistry;
    private final KafkaService kafkaService;
    private final TransactionTemplate tx;
    private final Clock clock;

    @Scheduled(initialDelayString = "${fqs.reservation.scheduler-initial-delay:PT10S}",
            fixedDelayString = "${fqs.reservation.scheduler-interval:PT15S}")
    public void tick() {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);

        for (Queue q : queueRepository.findQueuesToEnd(NOT_ENDED, now)) {
            move(q, QueueStatus.ENDED, now);
        }
        for (Queue q : queueRepository.findQueuesToActivate(now)) {
            move(q, QueueStatus.ACTIVE, now);
        }
        for (Queue q : queueRepository.findQueuesToClose(now)) {
            move(q, QueueStatus.CLOSING, now);
        }
    }

    private void move(Queue candidate, QueueStatus to, LocalDateTime now) {
        QueueStatus from = candidate.getStatus();
        try {
            Queue moved = tx.execute(s -> {
                int changed = queueRepository.transition(candidate.getId(), from, to, to.isTerminal() ? now : null);
                return changed == 1 ? queueRepository.findById(candidate.getId()).orElse(null) : null;
            });
            if (moved == null) {
                return; // 다른 인스턴스가 먼저 옮겼거나, 그 사이 상태가 바뀌었어요.
            }
            redisRegistry.updateStatus(moved);
            if (to == QueueStatus.ACTIVE) {
                kafkaService.startQueueCommand(moved.getTenantId(), moved.getId());
            } else if (to == QueueStatus.ENDED) {
                kafkaService.endQueueCommand(moved.getTenantId(), moved.getId());
            }
            log.info("Reservation queue {} moved {} -> {}", moved.getId(), from, to);
        } catch (Exception e) {
            log.error("Failed to move queue {} {} -> {}: {}", candidate.getId(), from, to, e.toString(), e);
        }
    }
}
