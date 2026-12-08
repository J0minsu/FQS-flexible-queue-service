package com.f4.fqs.queue.application.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.kafka_common.message.QueueCommand;
import com.f4.fqs.commons.reactive_kafka.kafka.producer.EventSourcingExecutor;
import com.f4.fqs.queue.presentation.exception.QueueErrorCode;
import com.f4.fqs.queue.redis.service.RedisService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 무상태 큐 서버. 어떤 큐의 요청이든 받아서 queueId 로 Redis 키를 골라요.
 * 이벤트의 serviceName 에는 queueId 를 넣어요 (이벤트 스키마 재설계 전까지의 임시 규칙).
 */
@Service
public class QueueService {

    private final RedisService redisService;
    private final EventSourcingExecutor executor;
    private final int maxConsumeSize;

    public QueueService(RedisService redisService,
                        EventSourcingExecutor executor,
                        @Value("${fqs.queue.max-consume-size:1000}") int maxConsumeSize) {
        this.redisService = redisService;
        this.executor = executor;
        this.maxConsumeSize = maxConsumeSize;
    }

    public Mono<String> createUserIdAndAddOnQueue(long queueId) {

        UUID userId = UUID.randomUUID();

        // 진입이 거절되면(상한, 상태) 에러가 그대로 올라가고 이벤트는 발행하지 않아요.
        return redisService.lineUp(queueId, userId)
                .flatMap(seq -> executor.createEvent(
                        QueueCommand.addQueueCommand(String.valueOf(queueId), userId, LocalDateTime.now())))
                .thenReturn(userId.toString());
    }

    public Mono<List<String>> consume(long queueId, int size) {

        if (size <= 0) {
            return Mono.error(new BusinessException(QueueErrorCode.CONSUME_SIZE_MUST_BE_OVER_ZERO));
        }
        if (size > maxConsumeSize) {
            return Mono.error(new BusinessException(QueueErrorCode.CONSUME_SIZE_TOO_LARGE));
        }

        return redisService.consume(queueId, size)
                .flatMap(list ->
                    Flux.fromIterable(list)
                        .flatMapSequential(userId ->
                            executor.createEvent(
                                QueueCommand.consumeQueueCommand(String.valueOf(queueId), UUID.fromString(userId), LocalDateTime.now())
                            )
                            .then(Mono.just(userId))
                        ).collectList()
                );
    }

    public Mono<Long> getCurrentOrder(long queueId, String identifier) {

        return redisService.getMyRank(queueId, identifier);

    }
}
