package com.f4.fqs.queue_manage.infrastructure.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Redis 복구 감시(그리고 이후 예약 스케줄러 D2)를 켜요. 테스트나 일회성 실행에서는 fqs.scheduling.enabled=false 로 끌 수 있어요. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "fqs.scheduling.enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
