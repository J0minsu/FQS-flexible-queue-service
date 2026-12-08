package com.f4.fqs.queue.redis.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.queue.presentation.exception.QueueErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.ReactiveRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

import static com.f4.fqs.commons.domain.util.CommonConstraints.QUEUE_NAME;


@Service
@RequiredArgsConstructor
@Slf4j
public class RedisService {

    private final ReactiveRedisTemplate<String, String> reactiveRedisTemplate;


    public Mono<Boolean> lineUp(UUID userId) {

        LocalDateTime now = LocalDateTime.now();

        return reactiveRedisTemplate.opsForZSet()
                .add(QUEUE_NAME, userId.toString(), now.toEpochSecond(ZoneOffset.UTC) + (now.getNano() / 1000000000.0));

    }

    /**
     * 대기열 앞에서부터 최대 size 명을 꺼낸다.
     * <p>
     * ZPOPMIN 은 "조회 + 삭제"를 Redis 안에서 한 번에 처리하는 원자적 명령이라,
     * 여러 요청(또는 여러 서버 인스턴스)이 동시에 consume 해도 같은 사용자가 두 번 반환되지 않는다.
     * (이전 구현은 ZRANGE 후 ZREMRANGEBYRANK 를 따로 호출해서, 그 사이에 다른 요청이 끼어들면 중복/유실이 생겼다.)
     */
    public Mono<List<String>> consume(int size) {

        return reactiveRedisTemplate.opsForZSet()
                .popMin(QUEUE_NAME, size)
                .map(ZSetOperations.TypedTuple::getValue)
                .collectList();

    }

    public Mono<Long> getMyRank(String userId) {

        // ZRANK 는 대기열에 없으면 에러가 아니라 빈 결과(nil)를 돌려줘요. 빈 Mono 를 그대로 반환하면
        // 본문 없는 200 이 나가서, 대기열에 없는 사용자도 에러 코드로 알려 줘요.
        return reactiveRedisTemplate.opsForZSet().rank(QUEUE_NAME, userId)
                .switchIfEmpty(Mono.error(() -> new BusinessException(QueueErrorCode.NOT_EXIST_WAITING_INFO)));

    }

}