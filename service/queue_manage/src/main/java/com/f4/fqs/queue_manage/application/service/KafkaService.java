package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.commons.kafka.publish.QueueEventPublisher;
import com.f4.fqs.commons.kafka.message.QueueEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 큐 단위 이벤트(시작/종료)를 발행해요. 결과를 기다리지 않고, 실패는 로그와 지표로만 남아요. */
@Service
@RequiredArgsConstructor
public class KafkaService {

    private final QueueEventPublisher publisher;

    public void startQueueCommand(Long tenantId, long queueId) {
        publisher.publishBestEffort(QueueEvent.startQueue(tenantId, queueId));
    }

    public void endQueueCommand(Long tenantId, long queueId) {
        publisher.publishBestEffort(QueueEvent.endQueue(tenantId, queueId));
    }
}
