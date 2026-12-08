package com.f4.fqs.queue_manage.infrastructure.config;

import com.f4.fqs.queue_manage.domain.reservation.ReservationPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class ReservationConfig {

    /**
     * 공유 티어 전체 용량(단위)과 고객당 비율. 기본 20 단위(초당 300명 입장, 동시 15만 명 대기), 고객당 30%(6 단위).
     * 공유 Redis 와 큐 서버 풀을 키우면 이 값을 올려요.
     */
    @Bean
    public ReservationPolicy reservationPolicy(@Value("${fqs.reservation.capacity-units:20}") int capacityUnits,
                                               @Value("${fqs.reservation.tenant-share:0.3}") double tenantShare) {
        return new ReservationPolicy(capacityUnits, tenantShare);
    }

    /** 테스트에서 시간을 고정할 수 있게 시계를 빈으로 둬요. 항상 UTC. */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
