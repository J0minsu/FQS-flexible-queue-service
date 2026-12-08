package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.queue_manage.application.response.CloseQueueResponse;
import com.f4.fqs.queue_manage.application.response.CreateQueueResponse;
import com.f4.fqs.queue_manage.application.response.QueueInfo;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.infrastructure.redis.QueueRedisRegistry;
import com.f4.fqs.queue_manage.infrastructure.repository.QueueRepository;
import com.f4.fqs.queue_manage.presentation.request.CreateQueueRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

import static com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode.QUEUE_NOT_FOUND;

/**
 * 큐 생성은 "DB 에 기록 + Redis 에 메타 등록" 이 전부예요. 컨테이너를 띄우지 않아서 바로 끝나요.
 * Redis 쓰기가 실패하면 예외가 올라가 DB 트랜잭션도 롤백돼요.
 */
@Slf4j
@Transactional(readOnly = true)
@RequiredArgsConstructor
@Service
public class QueueService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final QueueRepository queueRepository;
    private final QueueRedisRegistry redisRegistry;
    private final KafkaService kafkaService;

    @Transactional
    public CreateQueueResponse createQueue(CreateQueueRequest request, Long tenantId, Long userId) {
        String secretKey = generateSecretKey();

        Queue queue = queueRepository.save(Queue.createShared(
                tenantId, userId, request.name(), QueueRedisKeys.sha256Hex(secretKey), request.maxWaitingOrDefault()));
        redisRegistry.register(queue);

        kafkaService.startQueueCommand(queue.getTenantId(), queue.getId());
        return new CreateQueueResponse(queue.getId(), secretKey);
    }

    public List<QueueInfo> getQueues(Long tenantId) {
        return queueRepository.findByTenantIdOrderByIdDesc(tenantId).stream()
                .map(QueueInfo::fromQueue)
                .toList();
    }

    /**
     * 예약 스케줄러(D2)가 생기기 전까지는 닫으면 바로 ENDED 예요. 이미 끝난 큐를 다시 닫으면 상태 머신이 막아요.
     */
    @Transactional
    public CloseQueueResponse closeQueue(Long queueId, Long tenantId) {
        Queue queue = findOwnedQueue(queueId, tenantId);
        queue.changeStatus(QueueStatus.ENDED, LocalDateTime.now());
        redisRegistry.updateStatus(queue);

        kafkaService.endQueueCommand(queue.getTenantId(), queue.getId());
        return new CloseQueueResponse(queue.getId(), queue.getStatus(), queue.getEndedAt());
    }

    /** 다른 tenant 의 큐는 "없는 큐" 로 응답해요. 있는지 없는지도 알려 주지 않아요. */
    private Queue findOwnedQueue(Long queueId, Long tenantId) {
        return queueRepository.findById(queueId)
                .filter(queue -> queue.isOwnedBy(tenantId))
                .orElseThrow(() -> new BusinessException(QUEUE_NOT_FOUND));
    }

    /** 32바이트(256비트) 난수를 URL-safe Base64 로. 예전에는 16자로 잘라 96비트였어요. */
    static String generateSecretKey() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
