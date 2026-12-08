package com.f4.fqs.queue_manage.application.response;

import com.f4.fqs.commons.domain.queue.QueueStatus;

import java.time.LocalDateTime;

public record CloseQueueResponse(
        Long queueId,
        QueueStatus status,
        LocalDateTime endedAt
) {
}
