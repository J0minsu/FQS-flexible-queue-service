package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.commons.kafka.producer.EventSourcingExecutor;
import com.f4.fqs.commons.kafka_common.message.QueueCommand;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/** 이벤트의 serviceName 자리에는 queueId 를 넣어요 (이벤트 스키마 재설계 전까지의 임시 규칙, 큐 서버와 같아요). */
@Slf4j
@Service
@RequiredArgsConstructor
public class KafkaService {

    private final EventSourcingExecutor executor;

    public void startQueueCommand(long queueId) {
        executor.createEvent(QueueCommand.startQueueCommand(String.valueOf(queueId), null, LocalDateTime.now()));
    }

    public void endQueueCommand(long queueId) {
        executor.createEvent(QueueCommand.endQueueCommand(String.valueOf(queueId), null, LocalDateTime.now()));
    }
}
