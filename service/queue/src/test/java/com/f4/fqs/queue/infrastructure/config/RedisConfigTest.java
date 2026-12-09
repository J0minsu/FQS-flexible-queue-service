package com.f4.fqs.queue.infrastructure.config;

import com.f4.fqs.queue.redis.service.RedisService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.cache.CacheAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisReactiveAutoConfiguration;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 자동 구성이 만드는 reactiveStringRedisTemplate 과 RedisConfig 의 템플릿이 같은 타입이라도
 * RedisService 가 주입받을 수 있어야 해요. 예전에는 여기서 기동이 실패했어요 (부하 테스트 환경 구성 중 발견).
 * Redis 에 연결하지는 않아요 (연결은 첫 명령 때 맺어요).
 */
class RedisConfigTest {

    @Test
    void RedisService_가_RedisConfig_의_템플릿을_주입받는다() {
        new ApplicationContextRunner()
                // 실제 앱처럼 "10m" 같은 Duration 값을 읽게 해요
                .withInitializer(ctx -> ctx.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
                .withConfiguration(AutoConfigurations.of(
                        RedisAutoConfiguration.class, RedisReactiveAutoConfiguration.class, CacheAutoConfiguration.class))
                .withUserConfiguration(RedisConfig.class)
                .withBean(RedisService.class)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasBean("reactiveStringRedisTemplate");
                    assertThat(ctx.getBean(RedisService.class)).isNotNull();
                });
    }
}
