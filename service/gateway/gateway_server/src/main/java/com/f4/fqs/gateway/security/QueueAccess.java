package com.f4.fqs.gateway.security;

import com.f4.fqs.commons.domain.queue.QueueTier;

/**
 * secretKey 하나로 알아낸 "이 요청이 갈 큐" 정보. 인증과 라우팅을 Redis 조회 한 번으로 끝내려고 같이 담아요.
 *
 * @param endpoint 전용 티어 큐의 주소 (예: http://queue.tenant-7.svc:19096). 공유 티어는 비어 있어요.
 */
public record QueueAccess(long queueId, String tenantId, QueueTier tier, String endpoint) {

    public static final String EXCHANGE_ATTRIBUTE = QueueAccess.class.getName();

    public boolean isDedicated() {
        return tier == QueueTier.DEDICATED && endpoint != null && !endpoint.isBlank();
    }
}
