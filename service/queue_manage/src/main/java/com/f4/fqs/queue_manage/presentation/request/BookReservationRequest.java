package com.f4.fqs.queue_manage.presentation.request;

import com.f4.fqs.queue_manage.domain.reservation.ReservationPackage;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.OffsetDateTime;

/**
 * 공유 티어 예약 요청. 시각은 ISO-8601 에 오프셋을 붙여서 보내요 (예: {@code 2027-01-10T19:00:00+09:00}).
 * 서버는 UTC 로 바꿔서 저장하고, 응답도 UTC({@code Z})로 돌려줘요.
 *
 * @param name                  큐 표시 이름
 * @param packageSize           S/M/L = 1/2/4 단위
 * @param startAt               운영 시작 (15분 단위)
 * @param endAt                 운영 종료 (15분 단위, 30분~24시간)
 * @param admissionCloseMinutes 종료 몇 분 전에 신규 진입을 막을지 (5~30). 비우면 운영 시간의 10%.
 */
public record BookReservationRequest(
        @NotBlank @Size(max = 50, message = "큐 이름은 50자 이하여야 합니다.")
        String name,
        @NotNull ReservationPackage packageSize,
        @NotNull OffsetDateTime startAt,
        @NotNull OffsetDateTime endAt,
        Integer admissionCloseMinutes
) {
}
