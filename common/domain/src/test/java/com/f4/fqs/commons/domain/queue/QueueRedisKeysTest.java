package com.f4.fqs.commons.domain.queue;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class QueueRedisKeysTest {

    @Test
    void 한_큐의_키는_같은_해시_태그를_쓴다() {
        assertThat(QueueRedisKeys.waiting(42)).isEqualTo("queue:{42}:waiting");
        assertThat(QueueRedisKeys.meta(42)).isEqualTo("queue:{42}:meta");
        assertThat(QueueRedisKeys.admitted(42)).isEqualTo("queue:{42}:admitted");
        assertThat(QueueRedisKeys.seq(42)).isEqualTo("queue:{42}:seq");
        assertThat(QueueRedisKeys.outbox(42)).isEqualTo("queue:{42}:outbox");
        assertThat(QueueRedisKeys.outboxLock(42)).isEqualTo("queue:{42}:outbox-lock");
    }

    @Test
    void 아웃박스_키에서_queueId를_꺼낸다() {
        assertThat(QueueRedisKeys.queueIdOfOutbox(QueueRedisKeys.outbox(42))).isEqualTo(42L);
        assertThat(QueueRedisKeys.queueIdOfOutbox("queue:{42}:waiting")).isEqualTo(-1L);
        assertThat(QueueRedisKeys.queueIdOfOutbox("queue:{abc}:outbox")).isEqualTo(-1L);
        assertThat(QueueRedisKeys.queueIdOfOutbox(null)).isEqualTo(-1L);
    }

    @Test
    void secretKey_원문은_키에_남지_않는다() {
        String key = QueueRedisKeys.secret("Z0-piGC3ZP0ghe9x");

        assertThat(key).startsWith("secret:").doesNotContain("Z0-piGC3ZP0ghe9x").hasSize("secret:".length() + 64);
        assertThat(QueueRedisKeys.secret("Z0-piGC3ZP0ghe9x")).isEqualTo(key);
    }

    @Test
    void 상태_전이_규칙() {
        assertThat(QueueStatus.ACTIVE.canTransitionTo(QueueStatus.CLOSING)).isTrue();
        assertThat(QueueStatus.ACTIVE.canTransitionTo(QueueStatus.ENDED)).isTrue();
        assertThat(QueueStatus.ENDED.canTransitionTo(QueueStatus.ACTIVE)).isFalse();
        assertThat(QueueStatus.ENDED.canTransitionTo(QueueStatus.ENDED)).isFalse();
        assertThat(QueueStatus.CLOSING.acceptsEnqueue()).isFalse();
        assertThat(QueueStatus.CLOSING.acceptsConsume()).isTrue();
    }
}
