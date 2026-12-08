package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.gateway_domain.domain.ApiRoute;
import com.f4.fqs.queue_manage.application.response.CloseQueueResponse;
import com.f4.fqs.queue_manage.application.response.CreateQueueResponse;
import com.f4.fqs.queue_manage.application.response.QueueInfo;
import com.f4.fqs.queue_manage.application.response.UpdateQueueExpirationTimeResponse;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.infrastructure.docker.DockerService;
import com.f4.fqs.queue_manage.infrastructure.repository.QueueRepository;
import com.f4.fqs.queue_manage.presentation.request.CreateQueueRequest;
import com.f4.fqs.queue_manage.presentation.request.UpdateExpirationTimeRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestTemplate;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;

import static com.f4.fqs.gateway_domain.domain.GatewayConstant.ROUTE_KEY_PREFIX;
import static com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode.*;

@Slf4j
@Transactional(readOnly = true)
@RequiredArgsConstructor
@Service
public class QueueService {

    private final QueueRepository queueRepository;
    private final StringRedisTemplate stringRedisTemplate;
    private final RedisTemplate<String, ApiRoute> redisRouteTemplate;
    private final DockerService dockerService;
    private final PortManager portManager;
    private final RestTemplate restTemplate;
    private final KafkaService kafkaService;

    private static final String HTTP_METHOD_ALL = "ALL";

    @Value("${docker.image-name}")
    private String dockerImage;

    @Value("${gateway.refresh-url}")
    private String refreshUrl;

    @Transactional
    public CreateQueueResponse createQueue(CreateQueueRequest request, Long userId) {
        validateQueueName(request.name());

        int springPort = portManager.allocateSpringPort();
        int redisPort = portManager.allocateRedisPort();
        String secretKey = generateRandomString();

        Queue savedQueue = saveQueue(request, secretKey, userId, springPort, redisPort);
        this.saveQueueInfoToRedis(secretKey, savedQueue);
        this.addApiRoute(savedQueue);
        this.runDockerService(savedQueue.getName(), springPort, redisPort);

        kafkaService.startQueueCommand(request.name());

        return new CreateQueueResponse(savedQueue.getId(), savedQueue.getSecretKey());
    }

    private void validateQueueName(String queueName) {
        if (queueRepository.existsByName(queueName)) {
            throw new BusinessException(QUEUE_NAME_DUPLICATE);
        }
    }

    private Queue saveQueue(CreateQueueRequest request, String secretKey, Long userId, int springPort, int redisPort) {
        Queue queue = Queue.from(request, secretKey, userId, springPort, redisPort);
        return queueRepository.save(queue);
    }

    /**
     * 게이트웨이가 "이 secretKey 가 이 큐의 키인지"를 검사할 때 읽는 매핑.
     * key = secretKey (Set), member = queueName (따옴표 없는 평문 문자열)
     */
    private void saveQueueInfoToRedis(String secretKey, Queue queue) {
        stringRedisTemplate.opsForSet().add(secretKey, queue.getName());
    }

    private void addApiRoute(Queue savedQueue) {
        ApiRoute apiRoute = createApiRoute(savedQueue);
        redisRouteTemplate.opsForValue().set(ROUTE_KEY_PREFIX + savedQueue.getId(), apiRoute);
        this.refreshRoutes();
    }

    private ApiRoute createApiRoute(Queue savedQueue) {
        String routeName = String.format("%s_queue_server", savedQueue.getName());
        String serviceUrl = String.format("lb://%s", savedQueue.getName());
        String routePath = String.format("/%s/queue/**", savedQueue.getName());

        return new ApiRoute(routeName, serviceUrl, HTTP_METHOD_ALL, routePath);
    }

    private void runDockerService(String queueName, int springPort, int redisPort) {
        dockerService.runServices(queueName, springPort, redisPort, dockerImage);
    }

    private String generateRandomString() {
        SecureRandom secureRandom = new SecureRandom();
        byte[] randomBytes = new byte[16];
        secureRandom.nextBytes(randomBytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes).substring(0, 16);
    }


    public List<QueueInfo> getQueueInfoByUserId(Long userId) {
        List<Queue> queues = queueRepository.findByUserId(userId);
        return queues.stream()
                .map(QueueInfo::fromQueue)
                .toList();
    }

    @Transactional
    public UpdateQueueExpirationTimeResponse updateExpirationTime(Long queueId, Long userId, UpdateExpirationTimeRequest request) {
        Queue queue = this.validateQueueOwnership(queueId, userId);
        queue.updateExpirationTime(request.expirationTime());
        return new UpdateQueueExpirationTimeResponse(queue.getId(), queue.getExpirationTime());
    }

    @Transactional
    public CloseQueueResponse closeQueue(Long queueId, Long userId) {
        Queue queue = this.validateQueueOwnership(queueId, userId);
        queue.closeQueue(false, LocalDateTime.now());
        dockerService.stopServices(queue.getName());
        portManager.releaseSpringPort(queue.getSpringPort());
        portManager.releaseRedisPort(queue.getRedisPort());
        redisRouteTemplate.delete(ROUTE_KEY_PREFIX + queue.getId());
        stringRedisTemplate.delete(queue.getSecretKey()); // 닫힌 큐의 secretKey 는 더 이상 통과되지 않아야 한다
        this.refreshRoutes();
        kafkaService.startQueueCommand(queue.getName());
        return new CloseQueueResponse(queue.getId(), queue.getExpirationTime());
    }

    private Queue validateQueueOwnership(Long queueId, Long userId) {
        Queue queue = queueRepository.findById(queueId)
                .orElseThrow(() -> new BusinessException(QUEUE_NOT_FOUND));

        if (!queue.getUserId().equals(userId)) {
            throw new BusinessException(QUEUE_USER_NOT_MATCHED);
        }

        return queue;
    }

    private void refreshRoutes() {
        String refreshRoutesUrl = refreshUrl; // TODO. 추후 webclient나 feignclient로 변경
        try {
            ResponseEntity<String> response = restTemplate.getForEntity(refreshRoutesUrl, String.class);

            if (response.getStatusCode().is2xxSuccessful()) {
                log.info("Successfully refreshed routes: {}", response.getBody());
            } else {
                log.warn("Failed to refresh routes. Status code: {}", response.getStatusCode());
            }
        } catch (Exception e) {
            log.error("Failed to refresh routes: {}", e.getMessage(), e);
        }
    }

    public Boolean validateSecretKeyAndQueueName(String secretKey, String queueName) {
        if (secretKey == null || secretKey.isBlank() || queueName == null || queueName.isBlank()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(stringRedisTemplate.opsForSet().isMember(secretKey, queueName))
                    // 이전 버전은 queueName 을 JSON 문자열("\"name\"")로 저장했으므로 기존 큐를 위해 함께 확인
                    || Boolean.TRUE.equals(stringRedisTemplate.opsForSet().isMember(secretKey, "\"" + queueName + "\""));
        } catch (Exception e) {
            log.warn("Failed to validate secret key for queue [{}]: {}", queueName, e.getMessage());
            return false;
        }
    }
}