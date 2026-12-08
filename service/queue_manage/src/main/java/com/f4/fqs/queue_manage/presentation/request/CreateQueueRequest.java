package com.f4.fqs.queue_manage.presentation.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * @param name       화면 표시용 이름. 큐를 가리키는 값은 생성 응답의 queueId 예요.
 * @param maxWaiting 동시 대기자 상한. 비우면 1 단위(7,500명). 최대 L 등급(4 단위, 30,000명).
 */
public record CreateQueueRequest(
        @NotBlank @Size(max = 50, message = "큐 이름은 50자 이하여야 합니다.")
        String name,
        @Positive @Max(value = CreateQueueRequest.MAX_WAITING_LIMIT, message = "동시 대기자 상한은 30,000명 이하여야 합니다.")
        Integer maxWaiting
) {
    public static final int DEFAULT_MAX_WAITING = 7_500;
    public static final int MAX_WAITING_LIMIT = 30_000;

    public int maxWaitingOrDefault() {
        return maxWaiting == null ? DEFAULT_MAX_WAITING : maxWaiting;
    }
}
