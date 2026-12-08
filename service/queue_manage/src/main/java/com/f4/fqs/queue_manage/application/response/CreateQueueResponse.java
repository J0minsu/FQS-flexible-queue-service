package com.f4.fqs.queue_manage.application.response;

/**
 * secretKey 원문은 이 응답에서 한 번만 보여 줘요. 서버에는 해시만 남아서 다시 조회할 수 없어요.
 * (예전 필드 이름 secreteKey 의 오타를 이번 API 변경에 맞춰 고쳤어요)
 */
public record CreateQueueResponse(
        Long queueId,
        String secretKey
) {
}
