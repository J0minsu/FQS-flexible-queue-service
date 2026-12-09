package com.f4.fqs.queue_manage.infrastructure.recovery;

import com.f4.fqs.commons.kafka_common.message.EventType;
import com.f4.fqs.commons.kafka_common.message.QueueEvent;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class QueueStateRebuilderTest {

    private static final Instant NOW = Instant.parse("2027-01-20T12:00:00Z");
    private static final Duration TTL = Duration.ofMinutes(10);

    private static QueueEvent add(long queueId, UUID user, long seq) {
        return new QueueEvent(1, UUID.randomUUID(), 7L, queueId, EventType.ADD_QUEUE, user, seq, NOW.minusSeconds(600));
    }

    private static QueueEvent consume(long queueId, UUID user, Instant at) {
        return new QueueEvent(1, UUID.randomUUID(), 7L, queueId, EventType.CONSUME_QUEUE, user, null, at);
    }

    @Test
    void 진입과_입장을_순서대로_접어서_남은_대기열과_seq를_만든다() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        QueueStateRebuilder r = new QueueStateRebuilder(List.of(42L), TTL, NOW);

        r.apply(add(42L, a, 1));
        r.apply(add(42L, b, 2));
        r.apply(add(42L, c, 3));
        r.apply(consume(42L, a, NOW.minusSeconds(60)));

        QueueStateRebuilder.QueueState state = r.result().get(0);
        assertThat(state.waiting).containsExactly(
                org.assertj.core.api.Assertions.entry(b, 2L), org.assertj.core.api.Assertions.entry(c, 3L));
        assertThat(state.maxSeq).isEqualTo(3L);
        assertThat(state.admitted).containsOnlyKeys(a);
        assertThat(state.admitted.get(a)).isEqualTo(NOW.minusSeconds(60).plus(TTL).toEpochMilli());
    }

    @Test
    void 아웃박스가_늦게_다시_보낸_입장_이벤트도_한_번만_반영되고_진입보다_먼저_와도_대기열에_되살아나지_않는다() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        QueueStateRebuilder r = new QueueStateRebuilder(List.of(42L), TTL, NOW);
        // 아웃박스는 같은 항목을 여러 번 보내도 eventId 와 시각이 같아요 (Kafka 장애 뒤 재전송)
        QueueEvent lateConsumeA = QueueEvent.consumeQueue(7L, 42L, a, UUID.randomUUID(), NOW.minusSeconds(120));
        QueueEvent consumeC = QueueEvent.consumeQueue(7L, 42L, c, UUID.randomUUID(), NOW.minusSeconds(30));

        r.apply(add(42L, a, 1));
        r.apply(add(42L, b, 2));
        r.apply(consumeC);           // c 의 입장 이벤트가 진입 이벤트보다 먼저 도착
        r.apply(add(42L, c, 3));
        r.apply(lateConsumeA);       // Kafka 가 살아난 뒤 늦게 도착
        r.apply(lateConsumeA);       // ack 유실로 한 번 더

        QueueStateRebuilder.QueueState state = r.result().get(0);
        assertThat(state.waiting).containsOnlyKeys(b);
        assertThat(state.admitted).containsOnlyKeys(a, c);
        assertThat(state.admitted.get(a)).isEqualTo(NOW.minusSeconds(120).plus(TTL).toEpochMilli());
        assertThat(state.maxSeq).isEqualTo(3L);
        assertThat(r.duplicatesSkipped()).isEqualTo(1);
    }

    @Test
    void 만료된_입장_기록은_되살리지_않지만_대기열에서는_뺀다() {
        UUID a = UUID.randomUUID();
        QueueStateRebuilder r = new QueueStateRebuilder(List.of(42L), TTL, NOW);

        r.apply(add(42L, a, 1));
        r.apply(consume(42L, a, NOW.minus(Duration.ofMinutes(11))));

        QueueStateRebuilder.QueueState state = r.result().get(0);
        assertThat(state.waiting).isEmpty();
        assertThat(state.admitted).isEmpty();
        assertThat(state.consumed).containsExactly(a);
    }

    @Test
    void 같은_eventId는_한_번만_반영하고_다른_큐와_끝난_큐는_버린다() {
        UUID a = UUID.randomUUID();
        QueueEvent dup = add(42L, a, 1);
        QueueStateRebuilder r = new QueueStateRebuilder(List.of(42L, 43L), TTL, NOW);

        r.apply(dup);
        r.apply(dup);
        r.apply(add(99L, UUID.randomUUID(), 1));          // 대상이 아닌 큐
        r.apply(add(43L, UUID.randomUUID(), 1));
        r.apply(new QueueEvent(1, UUID.randomUUID(), 7L, 43L, EventType.END_QUEUE, null, null, NOW));
        r.apply(null);                                     // 역직렬화 실패 레코드

        assertThat(r.duplicatesSkipped()).isEqualTo(1);
        assertThat(r.eventsRead()).isEqualTo(6);
        assertThat(r.result()).extracting(s -> s.queueId).containsExactly(42L);
    }

    @Test
    void seq가_없는_예전_진입_이벤트는_순서를_몰라서_건너뛰고_센다() {
        QueueStateRebuilder r = new QueueStateRebuilder(List.of(42L), TTL, NOW);

        r.apply(new QueueEvent(1, UUID.randomUUID(), 7L, 42L, EventType.ADD_QUEUE, UUID.randomUUID(), null, NOW));

        assertThat(r.addsWithoutSeq()).isEqualTo(1);
        assertThat(r.result().get(0).waiting).isEmpty();
    }
}
