package com.f4.fqs.queue.application.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.kafka_common.message.QueueCommand;
import com.f4.fqs.commons.reactive_kafka.kafka.producer.EventSourcingExecutor;
import com.f4.fqs.queue.presentation.exception.QueueErrorCode;
import com.f4.fqs.queue.redis.service.RedisService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import java.time.LocalDateTime;
import java.util.*;

@Slf4j
@RequiredArgsConstructor
@Service
public class QueueService {

    private final RedisService redisService;
    private final EventSourcingExecutor executor;

    @Value("${spring.application.name}")
    private String SERVICE_NAME;


    public Mono<String> createUserIdAndAddOnQueue() {

        UUID userId = UUID.randomUUID();

        // 대기열(Redis)에 실제로 들어갔을 때만 이벤트를 발행한다.
        return redisService.lineUp(userId)
                .filter(Boolean::booleanValue)
                .flatMap(added -> executor.createEvent(
                        QueueCommand.addQueueCommand(SERVICE_NAME, userId, LocalDateTime.now())))
                .thenReturn(userId.toString());

    }

    public Mono<List<String>> consume(int size) {

        if(size <= 0) {
            return Mono.error(new BusinessException(QueueErrorCode.CONSUME_SIZE_MUST_BE_OVER_ZERO));
        }

        return redisService.consume(size)
                .flatMap(list ->
                    // flatMapSequential: 발행은 병렬로 하되, 응답 순서는 대기열 순서를 유지한다.
                    Flux.fromIterable(list)
                        .flatMapSequential(userId ->
                            executor.createEvent(
                                QueueCommand.consumeQueueCommand(SERVICE_NAME, UUID.fromString(userId), LocalDateTime.now())
                            )
                            .then(Mono.just(userId))
                        ).collectList()
                );
    }




    public Mono<Long> getCurrentOrder(String identifier) {

        return redisService.getMyRank(identifier);

    }
}
