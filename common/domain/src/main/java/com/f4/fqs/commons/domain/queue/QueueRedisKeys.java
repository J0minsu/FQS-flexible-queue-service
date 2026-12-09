package com.f4.fqs.commons.domain.queue;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 큐 관련 Redis 키 규칙을 한 곳에 모아 둬요. queue_manage(쓰기), gateway(인증·라우팅), queue(대기열)가 같이 써요.
 *
 * <pre>
 * queue:{queueId}:meta      HASH  status, maxWaiting, tenantId        (queue_manage 가 쓰고 큐 서버가 읽어요)
 * queue:{queueId}:waiting   ZSET  member = 대기자 UUID, score = 진입 순번(seq)
 * queue:{queueId}:seq       STRING 진입 순번 카운터 (INCR)
 * queue:{queueId}:admitted  ZSET  member = 입장한 UUID, score = 입장 상태가 만료되는 시각(ms)
 * queue:{queueId}:outbox    STREAM 아직 Kafka 로 못 보낸 입장 이벤트 (type, userId, tenantId, at). 보내면 지워요
 * queue:{queueId}:outbox-lock STRING 아웃박스를 한 번에 한 곳만 비우게 하는 짧은 잠금
 * secret:{sha256(secretKey)} HASH queueId, tenantId, tier, status, endpoint  (게이트웨이가 한 번에 인증 + 라우팅)
 * </pre>
 *
 * {@code {queueId}} 의 중괄호는 Redis Cluster 의 해시 태그예요. 한 큐의 키가 같은 슬롯에 모여서
 * Lua 스크립트 하나가 여러 키를 같이 다룰 수 있어요.
 */
public final class QueueRedisKeys {

    public static final String FIELD_STATUS = "status";
    public static final String FIELD_MAX_WAITING = "maxWaiting";
    public static final String FIELD_TENANT_ID = "tenantId";
    public static final String FIELD_QUEUE_ID = "queueId";
    public static final String FIELD_TIER = "tier";
    public static final String FIELD_ENDPOINT = "endpoint";

    private QueueRedisKeys() {
    }

    public static String meta(long queueId) {
        return prefix(queueId) + "meta";
    }

    public static String waiting(long queueId) {
        return prefix(queueId) + "waiting";
    }

    public static String seq(long queueId) {
        return prefix(queueId) + "seq";
    }

    public static String admitted(long queueId) {
        return prefix(queueId) + "admitted";
    }

    public static String outbox(long queueId) {
        return prefix(queueId) + "outbox";
    }

    public static String outboxLock(long queueId) {
        return prefix(queueId) + "outbox-lock";
    }

    /** 모든 큐의 아웃박스를 찾는 SCAN 패턴. Redis glob 에서 중괄호는 특수문자가 아니에요. */
    public static final String OUTBOX_SCAN_PATTERN = "queue:{*}:outbox";

    /** {@code queue:{42}:outbox} → 42. 형식이 다르면 -1. */
    public static long queueIdOfOutbox(String key) {
        if (key == null || !key.startsWith("queue:{") || !key.endsWith("}:outbox")) {
            return -1;
        }
        try {
            return Long.parseLong(key.substring("queue:{".length(), key.length() - "}:outbox".length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** secretKey 원문은 저장하지 않고 SHA-256 해시로만 키를 만들어요. */
    public static String secret(String secretKey) {
        return "secret:" + sha256Hex(secretKey);
    }

    public static String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static String prefix(long queueId) {
        return "queue:{" + queueId + "}:";
    }
}
