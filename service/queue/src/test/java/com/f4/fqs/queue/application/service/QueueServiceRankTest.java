package com.f4.fqs.queue.application.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.reactive_kafka.kafka.producer.EventSourcingExecutor;
import com.f4.fqs.queue.application.response.RankResponse;
import com.f4.fqs.queue.presentation.exception.QueueErrorCode;
import com.f4.fqs.queue.redis.service.RedisService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class QueueServiceRankTest {

    private RedisService redisService;
    private QueueService queueService;

    @BeforeEach
    void setUp() {
        redisService = mock(RedisService.class);
        queueService = new QueueService(redisService, mock(EventSourcingExecutor.class), mock(com.f4.fqs.queue.infrastructure.outbox.AdmissionOutboxRelay.class), 1000);
    }

    @Test
    void 대기_중이면_순번과_폴링_간격을_준다() {
        when(redisService.getMyRank(42L, "u")).thenReturn(Mono.just(250L));

        RankResponse response = queueService.getCurrentOrder(42L, "u").block();

        assertThat(response).isEqualTo(new RankResponse(RankResponse.Status.WAITING, 250, 5));
    }

    @Test
    void 이미_입장했으면_에러가_아니라_ADMITTED로_답한다() {
        when(redisService.getMyRank(42L, "u"))
                .thenReturn(Mono.error(new BusinessException(QueueErrorCode.ALREADY_ADMITTED)));

        RankResponse response = queueService.getCurrentOrder(42L, "u").block();

        assertThat(response.status()).isEqualTo(RankResponse.Status.ADMITTED);
    }

    @Test
    void 대기열에_없는_사용자는_그대로_QUEUE_001_에러다() {
        // SDK 시작 점검이 이 에러 코드로 "키는 유효하다" 를 판단해요.
        when(redisService.getMyRank(42L, "x"))
                .thenReturn(Mono.error(new BusinessException(QueueErrorCode.NOT_EXIST_WAITING_INFO)));

        assertThatThrownBy(() -> queueService.getCurrentOrder(42L, "x").block())
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(QueueErrorCode.NOT_EXIST_WAITING_INFO);
    }
}
