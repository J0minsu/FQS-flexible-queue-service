package com.f4.fqs.queue.application.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.kafka.message.QueueEvent;
import com.f4.fqs.commons.kafka.publish.ReactiveQueueEventPublisher;
import com.f4.fqs.queue.application.response.RankResponse;
import com.f4.fqs.queue.infrastructure.outbox.AdmissionOutboxRelay;
import com.f4.fqs.queue.presentation.exception.QueueErrorCode;
import com.f4.fqs.queue.redis.service.RedisService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.UUID;

/**
 * 무상태 큐 서버. 어떤 큐의 요청이든 받아서 queueId 로 Redis 키를 골라요.
 * tenantId 는 게이트웨이가 secretKey 를 확인하고 붙여 준 X-Tenant-Id 값이에요. 이벤트의 파티션 키에만 써요.
 */
@Service
public class QueueService {

    private final RedisService redisService;
    private final ReactiveQueueEventPublisher eventPublisher;
    private final AdmissionOutboxRelay outboxRelay;
    private final int maxConsumeSize;

    public QueueService(RedisService redisService,
                        ReactiveQueueEventPublisher eventPublisher,
                        AdmissionOutboxRelay outboxRelay,
                        @Value("${fqs.queue.max-consume-size:1000}") int maxConsumeSize) {
        this.redisService = redisService;
        this.eventPublisher = eventPublisher;
        this.outboxRelay = outboxRelay;
        this.maxConsumeSize = maxConsumeSize;
    }

    public Mono<String> createUserIdAndAddOnQueue(Long tenantId, long queueId) {

        UUID userId = UUID.randomUUID();

        // 진입이 거절되면(상한, 상태) 에러가 그대로 올라가고 이벤트는 발행하지 않아요.
        // seq 는 Redis 가 매긴 번호예요. 이벤트에 같이 실어야 Kafka 재생으로 원래 순서를 복구할 수 있어요.
        return redisService.lineUp(queueId, userId)
                .flatMap(seq -> eventPublisher.publishBestEffort(QueueEvent.addQueue(tenantId, queueId, userId, seq)))
                .thenReturn(userId.toString());
    }

    public Mono<List<String>> consume(Long tenantId, long queueId, int size) {

        if (size <= 0) {
            return Mono.error(new BusinessException(QueueErrorCode.CONSUME_SIZE_MUST_BE_OVER_ZERO));
        }
        if (size > maxConsumeSize) {
            return Mono.error(new BusinessException(QueueErrorCode.CONSUME_SIZE_TOO_LARGE));
        }

        // 입장 이벤트는 consume.lua 가 꺼내기와 같은 스크립트에서 아웃박스에 남겨요. 여기서는 바로 한 번 보내 보고,
        // Kafka 가 죽어 있으면 아웃박스에 남겨 둔 채 응답해요 (sweep 이 나중에 다시 보내요). 응답은 Kafka 와 상관없이 성공해요.
        return redisService.consume(tenantId, queueId, size)
                .flatMap(users -> users.isEmpty()
                        ? Mono.just(users)
                        : outboxRelay.drain(queueId).thenReturn(users));
    }

    /**
     * 순번 조회. 입장한 사용자는 에러(409)가 아니라 {@code ADMITTED} 상태로 답해요.
     * 대기열에 없는 사용자(QUEUE_001)와 없는 큐(QUEUE_004)는 그대로 에러예요. SDK 시작 점검이 QUEUE_001 에 기대요.
     */
    public Mono<RankResponse> getCurrentOrder(long queueId, String identifier) {

        return redisService.getMyRank(queueId, identifier)
                .map(RankResponse::waiting)
                .onErrorResume(QueueService::isAlreadyAdmitted, e -> Mono.just(RankResponse.admitted()));
    }

    private static boolean isAlreadyAdmitted(Throwable e) {
        return e instanceof BusinessException be && be.getErrorCode() == QueueErrorCode.ALREADY_ADMITTED;
    }
}
