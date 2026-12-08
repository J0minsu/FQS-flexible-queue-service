package com.f4.fqs.queue_manage.infrastructure.repository;

import com.f4.fqs.queue_manage.domain.reservation.Reservation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

    List<Reservation> findByTenantIdOrderByStartAtUtcDesc(Long tenantId);
}
