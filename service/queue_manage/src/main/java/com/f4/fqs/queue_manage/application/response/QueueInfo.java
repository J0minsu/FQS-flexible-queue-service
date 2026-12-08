package com.f4.fqs.queue_manage.application.response;

import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.commons.domain.queue.QueueTier;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDateTime;

/** secretKey 는 정책상 처음 발급할 때만 보여 줘요. */
public record QueueInfo(
        Long queueId,
        String name,
        QueueStatus status,
        QueueTier tier,
        int maxWaiting,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss")
        LocalDateTime createdAt,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss")
        LocalDateTime endedAt
) {
    public static QueueInfo fromQueue(Queue queue) {
        return new QueueInfo(
                queue.getId(),
                queue.getName(),
                queue.getStatus(),
                queue.getTier(),
                queue.getMaxWaiting(),
                queue.getCreatedAt(),
                queue.getEndedAt()
        );
    }
}
