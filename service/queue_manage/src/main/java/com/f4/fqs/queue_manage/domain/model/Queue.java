package com.f4.fqs.queue_manage.domain.model;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.commons.domain.queue.QueueTier;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

import static com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode.INVALID_QUEUE_STATUS_TRANSITION;

/**
 * 큐 한 개의 관리 정보. 대기열 데이터 자체는 Redis({@code queue:{id}:*})에 있고, 여기는 소유자와 상태만 기록해요.
 * <ul>
 *   <li>소유 단위는 tenant 예요. ROOT 사용자의 id 가 곧 tenantId 이고, 같은 tenant 의 IAM 사용자도 같은 큐를 봐요.</li>
 *   <li>name 은 화면 표시용이라 중복을 허용해요. 큐를 가리키는 값은 id 예요.</li>
 *   <li>secretKey 원문은 저장하지 않고 SHA-256 해시만 둬요. 원문은 생성 응답에서 한 번만 보여 줘요.</li>
 * </ul>
 */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "queues")
public class Queue extends BaseEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "queue_id")
    private Long id;

    @Column(nullable = false)
    private Long tenantId;

    @Column(nullable = false)
    private Long createdBy;

    @Column(nullable = false, length = 50)
    private String name;

    @Column(nullable = false, unique = true, length = 64)
    private String secretKeyHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private QueueStatus status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private QueueTier tier;

    /** 동시 대기자 상한. 진입 Lua 스크립트가 이 값을 넘으면 거절해요. */
    @Column(nullable = false)
    private int maxWaiting;

    private LocalDateTime endedAt;

    private Queue(Long tenantId, Long createdBy, String name, String secretKeyHash, QueueTier tier, int maxWaiting,
                  QueueStatus initialStatus) {
        this.tenantId = tenantId;
        this.createdBy = createdBy;
        this.name = name;
        this.secretKeyHash = secretKeyHash;
        this.tier = tier;
        this.maxWaiting = maxWaiting;
        this.status = initialStatus;
    }

    /** 예약 없이 바로 쓰는 공유 티어 큐. 만들자마자 ACTIVE 예요 (개발과 데모용 경로). */
    public static Queue createShared(Long tenantId, Long createdBy, String name, String secretKeyHash, int maxWaiting) {
        return new Queue(tenantId, createdBy, name, secretKeyHash, QueueTier.SHARED, maxWaiting, QueueStatus.ACTIVE);
    }

    /**
     * 예약으로 만든 공유 티어 큐. 시작 시각까지 RESERVED 라서 키는 있어도 진입은 거절돼요 (QUEUE_005).
     * 시작 시각에 스케줄러(D2)가 ACTIVE 로 바꿔요.
     */
    public static Queue createReserved(Long tenantId, Long createdBy, String name, String secretKeyHash, int maxWaiting) {
        return new Queue(tenantId, createdBy, name, secretKeyHash, QueueTier.SHARED, maxWaiting, QueueStatus.RESERVED);
    }

    public boolean isOwnedBy(Long tenantId) {
        return this.tenantId.equals(tenantId);
    }

    public void changeStatus(QueueStatus next, LocalDateTime now) {
        if (!status.canTransitionTo(next)) {
            throw new BusinessException(INVALID_QUEUE_STATUS_TRANSITION);
        }
        this.status = next;
        if (next.isTerminal()) {
            this.endedAt = now;
        }
    }
}
