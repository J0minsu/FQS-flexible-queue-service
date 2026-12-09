package com.f4.fqs.queue.infrastructure.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 아웃박스 sweep 을 주기적으로 돌려요. {@code fqs.outbox.sweep-enabled=false} 로 끌 수 있어요 (테스트, 디버깅).
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "fqs.outbox.sweep-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxSchedulingConfig {
}
