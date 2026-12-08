package com.f4.fqs.queue_manage.application.service;

import com.f4.fqs.commons.domain.exception.BusinessException;
import com.f4.fqs.commons.domain.queue.QueueRedisKeys;
import com.f4.fqs.commons.domain.queue.QueueStatus;
import com.f4.fqs.queue_manage.application.response.AvailabilityResponse;
import com.f4.fqs.queue_manage.application.response.BookReservationResponse;
import com.f4.fqs.queue_manage.domain.model.Queue;
import com.f4.fqs.queue_manage.domain.reservation.Reservation;
import com.f4.fqs.queue_manage.domain.reservation.ReservationPackage;
import com.f4.fqs.queue_manage.domain.reservation.ReservationPolicy;
import com.f4.fqs.queue_manage.domain.reservation.ReservationStatus;
import com.f4.fqs.queue_manage.infrastructure.redis.QueueRedisRegistry;
import com.f4.fqs.queue_manage.infrastructure.repository.CapacityLedger;
import com.f4.fqs.queue_manage.infrastructure.repository.QueueRepository;
import com.f4.fqs.queue_manage.infrastructure.repository.ReservationRepository;
import com.f4.fqs.queue_manage.presentation.exception.QueueErrorCode;
import com.f4.fqs.queue_manage.presentation.request.BookReservationRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ReservationServiceTest {

    private static final Instant NOW = Instant.parse("2027-01-01T00:00:00Z");

    private CapacityLedger ledger;
    private ReservationRepository reservations;
    private QueueRepository queues;
    private QueueRedisRegistry registry;
    private ReservationService service;

    @BeforeEach
    void setUp() {
        ledger = mock(CapacityLedger.class);
        reservations = mock(ReservationRepository.class);
        queues = mock(QueueRepository.class);
        registry = mock(QueueRedisRegistry.class);
        service = new ReservationService(new ReservationPolicy(20, 0.3), ledger, reservations, queues, registry,
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(queues.save(any(Queue.class))).thenAnswer(inv -> {
            Queue q = inv.getArgument(0);
            ReflectionTestUtils.setField(q, "id", 42L);
            return q;
        });
        when(reservations.save(any(Reservation.class))).thenAnswer(inv -> {
            Reservation r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "id", 9L);
            return r;
        });
    }

    private static BookReservationRequest request(String start, String end) {
        return new BookReservationRequest("콘서트", ReservationPackage.M,
                OffsetDateTime.parse(start), OffsetDateTime.parse(end), null);
    }

    @Test
    void 예약하면_용량을_잡고_RESERVED_큐와_secretKey를_바로_준다() {
        // 한국 시간 19:00~22:00 = UTC 10:00~13:00
        BookReservationResponse response =
                service.book(request("2027-01-20T19:00:00+09:00", "2027-01-20T22:00:00+09:00"), 7L, 70L);

        Instant start = Instant.parse("2027-01-20T10:00:00Z");
        verify(ledger).reserve(eq(7L), eq(ReservationPolicy.buckets(start, start.plus(Duration.ofHours(3)))), eq(2), eq(20), eq(6));

        ArgumentCaptor<Queue> queue = ArgumentCaptor.forClass(Queue.class);
        verify(queues).save(queue.capture());
        assertThat(queue.getValue().getStatus()).isEqualTo(QueueStatus.RESERVED);
        assertThat(queue.getValue().getMaxWaiting()).isEqualTo(15_000);
        assertThat(queue.getValue().getSecretKeyHash()).isEqualTo(QueueRedisKeys.sha256Hex(response.secretKey()));
        verify(registry).register(queue.getValue());

        assertThat(response.reservation().queueId()).isEqualTo(42L);
        assertThat(response.reservation().startAt()).isEqualTo(start);
        assertThat(response.reservation().admissionCloseAt()).isEqualTo(Instant.parse("2027-01-20T12:42:00Z"));
        assertThat(response.reservation().units()).isEqualTo(2);
    }

    @Test
    void 정책에_안_맞으면_용량을_건드리지_않는다() {
        assertThatThrownBy(() -> service.book(request("2027-01-20T19:10:00+09:00", "2027-01-20T22:00:00+09:00"), 7L, 70L))
                .extracting("errorCode").isEqualTo(QueueErrorCode.RESERVATION_NOT_ALIGNED);
        verifyNoInteractions(ledger, queues, registry);
    }

    @Test
    void 용량이_모자라면_큐를_만들지_않는다() {
        doThrow(new BusinessException(QueueErrorCode.CAPACITY_EXHAUSTED))
                .when(ledger).reserve(anyLong(), anyList(), anyInt(), anyInt(), anyInt());

        assertThatThrownBy(() -> service.book(request("2027-01-20T19:00:00+09:00", "2027-01-20T22:00:00+09:00"), 7L, 70L))
                .extracting("errorCode").isEqualTo(QueueErrorCode.CAPACITY_EXHAUSTED);
        verifyNoInteractions(queues, registry);
    }

    private Reservation existing(Instant start, Long tenantId) {
        Reservation r = new Reservation(tenantId, 70L, 42L, ReservationPackage.S, start, start.plus(Duration.ofHours(1)),
                start.plus(Duration.ofMinutes(54)));
        ReflectionTestUtils.setField(r, "id", 9L);
        when(reservations.findById(9L)).thenReturn(Optional.of(r));
        Queue q = Queue.createReserved(tenantId, 70L, "q", "hash", 7_500);
        ReflectionTestUtils.setField(q, "id", 42L);
        when(queues.findById(42L)).thenReturn(Optional.of(q));
        return r;
    }

    @Test
    void 시작_7일보다_전이면_취소하고_용량을_돌려주고_큐를_닫는다() {
        Instant start = NOW.plus(Duration.ofDays(10));
        Reservation r = existing(start, 7L);

        var response = service.cancel(9L, 7L);

        assertThat(response.status()).isEqualTo(ReservationStatus.CANCELLED);
        verify(ledger).release(7L, ReservationPolicy.buckets(start, start.plus(Duration.ofHours(1))), 1);
        assertThat(queues.findById(42L).orElseThrow().getStatus()).isEqualTo(QueueStatus.ENDED);
        verify(registry).updateStatus(any(Queue.class));
        assertThat(r.getCancelledAt()).isEqualTo(NOW);
    }

    @Test
    void 시작_7일_이내면_취소할_수_없다() {
        existing(NOW.plus(Duration.ofDays(6)), 7L);

        assertThatThrownBy(() -> service.cancel(9L, 7L))
                .extracting("errorCode").isEqualTo(QueueErrorCode.CANCEL_NOT_ALLOWED);
        verifyNoInteractions(ledger, registry);
    }

    @Test
    void 다른_고객의_예약은_없는_예약으로_답한다() {
        existing(NOW.plus(Duration.ofDays(10)), 7L);

        assertThatThrownBy(() -> service.cancel(9L, 8L))
                .extracting("errorCode").isEqualTo(QueueErrorCode.RESERVATION_NOT_FOUND);
    }

    @Test
    void 가용량은_전체_잔여와_내_한도_잔여_중_작은_값이다() {
        Instant from = Instant.parse("2027-01-20T10:00:00Z");
        Instant to = from.plus(Duration.ofMinutes(30));
        when(ledger.usage(0L, from, to)).thenReturn(Map.of(from, 18));
        when(ledger.usage(7L, from, to)).thenReturn(Map.of(from.plusSeconds(900), 5));

        AvailabilityResponse response = service.availability(from, to, 7L);

        assertThat(response.capacityUnits()).isEqualTo(20);
        assertThat(response.tenantLimitUnits()).isEqualTo(6);
        assertThat(response.buckets()).containsExactly(
                new AvailabilityResponse.Bucket(from, 2, 2),
                new AvailabilityResponse.Bucket(from.plusSeconds(900), 20, 1));
    }

    @Test
    void 가용량_조회는_31일까지만() {
        Instant from = Instant.parse("2027-01-01T00:00:00Z");
        assertThatThrownBy(() -> service.availability(from, from.plus(Duration.ofDays(32)), 7L))
                .extracting("errorCode").isEqualTo(QueueErrorCode.INVALID_AVAILABILITY_RANGE);
    }
}
