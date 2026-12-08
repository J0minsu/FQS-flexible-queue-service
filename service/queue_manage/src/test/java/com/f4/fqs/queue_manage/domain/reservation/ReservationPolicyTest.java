package com.f4.fqs.queue_manage.domain.reservation;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReservationPolicyTest {

    private final ReservationPolicy policy = new ReservationPolicy(20, 0.3);
    private final Instant now = Instant.parse("2027-01-01T00:07:00Z");
    private final Instant start = Instant.parse("2027-01-20T10:00:00Z");

    @Test
    void 기본_용량이면_고객_한도는_6단위다() {
        assertThat(policy.capacityUnits()).isEqualTo(20);
        assertThat(policy.tenantLimitUnits()).isEqualTo(6);
        assertThat(new ReservationPolicy(3, 0.3).tenantLimitUnits()).isEqualTo(1);
    }

    @Test
    void 정상_예약은_통과한다() {
        policy.validateWindow(start, start.plus(Duration.ofMinutes(30)), now);
        policy.validateWindow(start, start.plus(Duration.ofHours(24)), now);
    }

    @Test
    void 십오분_단위가_아니면_거절한다() {
        assertError(() -> policy.validateWindow(start.plusSeconds(60), start.plus(Duration.ofHours(1)), now),
                QueueErrorCode.RESERVATION_NOT_ALIGNED);
        assertError(() -> policy.validateWindow(start, start.plus(Duration.ofMinutes(50)), now),
                QueueErrorCode.RESERVATION_NOT_ALIGNED);
    }

    @Test
    void 운영_시간이_30분_미만이거나_24시간_초과면_거절한다() {
        assertError(() -> policy.validateWindow(start, start.plus(Duration.ofMinutes(15)), now),
                QueueErrorCode.RESERVATION_DURATION_OUT_OF_RANGE);
        assertError(() -> policy.validateWindow(start, start.plus(Duration.ofHours(24).plusMinutes(15)), now),
                QueueErrorCode.RESERVATION_DURATION_OUT_OF_RANGE);
        assertError(() -> policy.validateWindow(start, start, now),
                QueueErrorCode.RESERVATION_DURATION_OUT_OF_RANGE);
    }

    @Test
    void 지난_시각은_예약할_수_없다() {
        Instant past = Instant.parse("2026-12-31T23:45:00Z");
        assertError(() -> policy.validateWindow(past, past.plus(Duration.ofHours(1)), now),
                QueueErrorCode.RESERVATION_IN_PAST);
    }

    @ParameterizedTest(name = "운영 {0}분이면 종료 {1}분 전 입장 마감")
    @CsvSource({"30,5", "60,6", "180,18", "300,30", "1440,30"})
    void 입장_마감_기본값은_운영_시간의_10퍼센트를_5에서_30분으로_맞춘다(long minutes, long expectedBefore) {
        Instant end = start.plus(Duration.ofMinutes(minutes));

        Instant closeAt = policy.admissionCloseAt(start, end, null);

        assertThat(Duration.between(closeAt, end)).isEqualTo(Duration.ofMinutes(expectedBefore));
    }

    @Test
    void 입장_마감을_직접_정하면_5에서_30분_사이여야_한다() {
        Instant end = start.plus(Duration.ofHours(3));
        assertThat(policy.admissionCloseAt(start, end, 25)).isEqualTo(end.minus(Duration.ofMinutes(25)));
        assertError(() -> policy.admissionCloseAt(start, end, 4), QueueErrorCode.INVALID_ADMISSION_CLOSE);
        assertError(() -> policy.admissionCloseAt(start, end, 31), QueueErrorCode.INVALID_ADMISSION_CLOSE);
    }

    @Test
    void 시작_7일_이내에는_취소할_수_없다() {
        assertThat(policy.canCancel(start, start.minus(Duration.ofDays(7)))).isTrue();
        assertThat(policy.canCancel(start, start.minus(Duration.ofDays(7)).plusSeconds(1))).isFalse();
        assertThat(policy.canCancel(start, start.minus(Duration.ofDays(30)))).isTrue();
    }

    @Test
    void 버킷은_시작부터_끝_직전까지_15분_간격이다() {
        assertThat(ReservationPolicy.buckets(start, start.plus(Duration.ofHours(1))))
                .containsExactly(start, start.plusSeconds(900), start.plusSeconds(1800), start.plusSeconds(2700));
    }

    @Test
    void 고객_한도보다_큰_패키지는_거절한다() {
        ReservationPolicy tiny = new ReservationPolicy(10, 0.3); // 한도 3 단위
        tiny.validatePackage(ReservationPackage.M);
        assertError(() -> tiny.validatePackage(ReservationPackage.L), QueueErrorCode.TENANT_LIMIT_EXCEEDED);
    }

    private static void assertError(Runnable call, QueueErrorCode expected) {
        assertThatThrownBy(call::run)
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode").isEqualTo(expected);
    }
}
