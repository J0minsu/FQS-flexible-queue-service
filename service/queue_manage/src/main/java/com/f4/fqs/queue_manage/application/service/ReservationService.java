package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.queue_manage.application.response.AvailabilityResponse;
import com.f4.fqs.queue_manage.application.response.BookReservationResponse;
import com.f4.fqs.queue_manage.application.response.ReservationResponse;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.domain.reservation.CapacityBucket;
import com.f4.fqs.queue_manage.domain.reservation.Reservation;
import com.f4.fqs.queue_manage.domain.reservation.ReservationPolicy;
import com.f4.fqs.queue_manage.infrastructure.redis.QueueRedisRegistry;
import com.f4.fqs.queue_manage.infrastructure.repository.CapacityLedger;
import com.f4.fqs.queue_manage.infrastructure.repository.QueueRepository;
import com.f4.fqs.queue_manage.infrastructure.repository.ReservationRepository;
import com.f4.fqs.queue_manage.presentation.request.BookReservationRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode.*;

/**
 * 공유 티어 예약 (백로그 D1, D3).
 * <ol>
 *   <li>정책 확인 (15분 단위, 30분~24시간, 미래 시각, 패키지)</li>
 *   <li>용량 장부에서 전체 용량과 고객 한도를 같은 트랜잭션에서 조건부 차감</li>
 *   <li>RESERVED 큐를 만들고 secretKey 발급 (결정: 예약 즉시 queueId/secretKey)</li>
 * </ol>
 * 중간에 하나라도 실패하면 트랜잭션이 롤백돼서 용량도 돌아가요.
 */
@Service
@RequiredArgsConstructor
public class ReservationService {

    private final ReservationPolicy policy;
    private final CapacityLedger ledger;
    private final ReservationRepository reservationRepository;
    private final QueueRepository queueRepository;
    private final QueueRedisRegistry redisRegistry;
    private final Clock clock;

    @Transactional
    public BookReservationResponse book(BookReservationRequest request, Long tenantId, Long userId) {
        Instant now = clock.instant();
        Instant startAt = request.startAt() == null ? null : request.startAt().toInstant();
        Instant endAt = request.endAt() == null ? null : request.endAt().toInstant();

        policy.validateWindow(startAt, endAt, now);
        policy.validatePackage(request.packageSize());
        Instant admissionCloseAt = policy.admissionCloseAt(startAt, endAt, request.admissionCloseMinutes());

        int units = request.packageSize().units();
        ledger.reserve(tenantId, ReservationPolicy.buckets(startAt, endAt), units,
                policy.capacityUnits(), policy.tenantLimitUnits());

        String secretKey = QueueService.generateSecretKey();
        Queue queue = queueRepository.save(Queue.createReserved(
                tenantId, userId, request.name(), QueueRedisKeys.sha256Hex(secretKey), request.packageSize().maxWaiting()));
        Reservation reservation = reservationRepository.save(new Reservation(
                tenantId, userId, queue.getId(), request.packageSize(), startAt, endAt, admissionCloseAt));

        // RESERVED 로 등록해 두면 게이트웨이 인증은 되지만 큐 서버가 진입을 거절해요(QUEUE_005). 시작 시각에 ACTIVE 로 바뀌어요.
        redisRegistry.register(queue);

        return new BookReservationResponse(ReservationResponse.from(reservation), secretKey);
    }

    @Transactional(readOnly = true)
    public List<ReservationResponse> getReservations(Long tenantId) {
        return reservationRepository.findByTenantIdOrderByStartAtUtcDesc(tenantId).stream()
                .map(ReservationResponse::from)
                .toList();
    }

    /** 시작 7일 이내면 취소할 수 없어요. 취소하면 용량을 돌려주고 연결된 큐를 ENDED 로 닫아요. */
    @Transactional
    public ReservationResponse cancel(Long reservationId, Long tenantId) {
        Reservation reservation = reservationRepository.findById(reservationId)
                .filter(r -> r.isOwnedBy(tenantId))
                .orElseThrow(() -> new BusinessException(RESERVATION_NOT_FOUND));

        Instant now = clock.instant();
        if (!policy.canCancel(reservation.getStartAt(), now)) {
            throw new BusinessException(CANCEL_NOT_ALLOWED);
        }
        reservation.cancel(now);
        ledger.release(tenantId, ReservationPolicy.buckets(reservation.getStartAt(), reservation.getEndAt()),
                reservation.getUnits());

        queueRepository.findById(reservation.getQueueId()).ifPresent(queue -> {
            if (!queue.getStatus().isTerminal()) {
                queue.changeStatus(QueueStatus.ENDED, LocalDateTime.ofInstant(now, ZoneOffset.UTC));
                redisRegistry.updateStatus(queue);
            }
        });
        return ReservationResponse.from(reservation);
    }

    /** [from, to) 의 15분 버킷별 남은 용량. 최대 31일. */
    @Transactional(readOnly = true)
    public AvailabilityResponse availability(Instant from, Instant to, Long tenantId) {
        if (from == null || to == null || !ReservationPolicy.isAligned(from) || !ReservationPolicy.isAligned(to)
                || !to.isAfter(from) || Duration.between(from, to).compareTo(ReservationPolicy.MAX_AVAILABILITY_RANGE) > 0) {
            throw new BusinessException(INVALID_AVAILABILITY_RANGE);
        }
        Map<Instant, Integer> shared = ledger.usage(CapacityBucket.SHARED_TIER_OWNER, from, to);
        Map<Instant, Integer> mine = ledger.usage(tenantId, from, to);

        List<AvailabilityResponse.Bucket> buckets = new ArrayList<>();
        for (Instant bucket : ReservationPolicy.buckets(from, to)) {
            int remaining = Math.max(0, policy.capacityUnits() - shared.getOrDefault(bucket, 0));
            int myRemaining = Math.max(0, policy.tenantLimitUnits() - mine.getOrDefault(bucket, 0));
            buckets.add(new AvailabilityResponse.Bucket(bucket, remaining, Math.min(remaining, myRemaining)));
        }
        return new AvailabilityResponse(policy.capacityUnits(), policy.tenantLimitUnits(), buckets);
    }
}
