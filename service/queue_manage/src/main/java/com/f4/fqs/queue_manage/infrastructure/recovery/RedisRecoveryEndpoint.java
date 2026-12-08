package com.f4.fqs.queue_manage.infrastructure.recovery;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.stereotype.Component;

/**
 * 운영자가 손으로 복구를 돌리는 actuator 엔드포인트: {@code POST /actuator/redisrecovery}.
 * 게이트웨이는 /api/queue/** 만 이 서비스로 보내서 외부에서는 닿지 않아요 (내부망 전용).
 */
@Component
@Endpoint(id = "redisrecovery")
@RequiredArgsConstructor
public class RedisRecoveryEndpoint {

    private final RedisRecoveryService recoveryService;

    @WriteOperation
    public RedisRecoveryService.RecoveryReport recover() {
        return recoveryService.recover();
    }
}
