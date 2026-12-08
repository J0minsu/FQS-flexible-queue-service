package com.f4.fqs.queue_manage.infrastructure.repository;

import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.domain.reservation.Reservation;
import com.f4.fqs.queue_manage.domain.reservation.ReservationPackage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumSet;

import static org.assertj.core.api.Assertions.assertThat;

/** 스케줄러용 JPQL(theta join, 조건부 UPDATE)이 실제로 동작하는지 H2 로 확인해요. */
@DataJpaTest
@TestPropertySource(properties = {
        "spring.jpa.properties.hibernate.hbm2ddl.auto=create-drop",
        "eureka.client.enabled=false",
        "fqs.scheduling.enabled=false"
})
class ReservationQueueQueryTest {

    private static final Instant START = Instant.parse("2027-01-20T10:00:00Z");

    @Autowired
    private TestEntityManager em;
    @Autowired
    private QueueRepository queues;

    private Queue reserved(String hash) {
        Queue q = em.persist(Queue.createReserved(7L, 7L, "q", hash, 7_500));
        em.persist(new Reservation(7L, 7L, q.getId(), ReservationPackage.S,
                START, START.plus(Duration.ofHours(1)), START.plus(Duration.ofMinutes(54))));
        em.flush();
        return q;
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    @Test
    void 시각에_따라_열고_마감하고_끝낼_큐를_찾는다() {
        Queue q = reserved("h1");

        assertThat(queues.findQueuesToActivate(utc(START.minusSeconds(1)))).isEmpty();
        assertThat(queues.findQueuesToActivate(utc(START))).extracting(Queue::getId).containsExactly(q.getId());
        assertThat(queues.findQueuesToActivate(utc(START.plus(Duration.ofHours(1))))).as("종료 뒤에는 열지 않음").isEmpty();

        assertThat(queues.transition(q.getId(), QueueStatus.RESERVED, QueueStatus.ACTIVE, null)).isEqualTo(1);
        assertThat(queues.transition(q.getId(), QueueStatus.RESERVED, QueueStatus.ACTIVE, null)).as("두 번째는 진다").isZero();

        assertThat(queues.findQueuesToClose(utc(START.plus(Duration.ofMinutes(53))))).isEmpty();
        assertThat(queues.findQueuesToClose(utc(START.plus(Duration.ofMinutes(54))))).hasSize(1);

        EnumSet<QueueStatus> live = EnumSet.of(QueueStatus.RESERVED, QueueStatus.ACTIVE, QueueStatus.CLOSING);
        assertThat(queues.findQueuesToEnd(live, utc(START.plus(Duration.ofMinutes(59))))).isEmpty();
        assertThat(queues.findQueuesToEnd(live, utc(START.plus(Duration.ofHours(1))))).hasSize(1);

        LocalDateTime endedAt = utc(START.plus(Duration.ofHours(1)));
        assertThat(queues.transition(q.getId(), QueueStatus.ACTIVE, QueueStatus.ENDED, endedAt)).isEqualTo(1);
        Queue ended = queues.findById(q.getId()).orElseThrow();
        assertThat(ended.getStatus()).isEqualTo(QueueStatus.ENDED);
        assertThat(ended.getEndedAt()).isEqualTo(endedAt);
        assertThat(queues.findQueuesToEnd(live, endedAt)).isEmpty();
    }

    @Test
    void 취소된_예약의_큐는_건드리지_않는다() {
        Queue q = reserved("h2");
        Reservation r = em.getEntityManager()
                .createQuery("select r from Reservation r where r.queueId = :id", Reservation.class)
                .setParameter("id", q.getId()).getSingleResult();
        r.cancel(START.minus(Duration.ofDays(10)));
        em.flush();

        assertThat(queues.findQueuesToActivate(utc(START))).isEmpty();
    }
}
