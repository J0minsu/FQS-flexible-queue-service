package com.f4.fqs.queue_manage.infrastructure.config;

import com.f4.fqs.queue_manage.application.service.ReservationScheduler;
import com.f4.fqs.queue_manage.infrastructure.recovery.RedisRecoveryService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * {@code @Scheduled} 의 지연/주기 문자열은 Spring 6.1 에서 숫자(ms)나 ISO-8601(PT30S)만 읽어요.
 * "30s" 같은 값이 들어가면 빈 생성이 실패해서 queue_manage 가 아예 기동하지 않아요 (부하 테스트 환경 구성 중 발견).
 * 코드의 기본값과 application.yml 의 값 둘 다로 스케줄 등록이 되는지 확인해요.
 */
class ScheduledConfigTest {

    @Configuration
    @EnableScheduling
    static class SchedulingOn {
    }

    @Test
    void 기본값으로_스케줄_등록이_된다() {
        contextRunner().run(ctx -> assertThat(ctx).hasNotFailed());
    }

    @Test
    void application_yml_값으로_스케줄_등록이_된다() throws IOException {
        List<PropertySource<?>> yml = new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yml"));

        contextRunner()
                .withInitializer(ctx -> yml.forEach(ctx.getEnvironment().getPropertySources()::addFirst))
                .run(ctx -> {
                    assertThat(ctx.getEnvironment().getProperty("fqs.recovery.check-interval")).isNotNull();
                    assertThat(ctx).hasNotFailed();
                });
    }

    private static ApplicationContextRunner contextRunner() {
        // 스케줄 메서드의 애노테이션만 보면 돼서 의존성은 목으로 대신해요 (인라인 목이라 클래스와 애노테이션이 그대로예요).
        return new ApplicationContextRunner()
                .withUserConfiguration(SchedulingOn.class)
                .withBean(ReservationScheduler.class, () -> mock(ReservationScheduler.class))
                .withBean(RedisRecoveryService.class, () -> mock(RedisRecoveryService.class));
    }
}
