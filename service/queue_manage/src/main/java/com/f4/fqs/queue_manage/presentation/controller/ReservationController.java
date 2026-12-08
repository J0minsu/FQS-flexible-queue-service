package com.f4.fqs.queue_manage.presentation.controller;

import com.f4.fqs.commons.domain.response.ResponseBody;
import com.f4.fqs.queue_manage.application.response.AvailabilityResponse;
import com.f4.fqs.queue_manage.application.response.BookReservationResponse;
import com.f4.fqs.queue_manage.application.response.ReservationResponse;
import com.f4.fqs.queue_manage.application.service.ReservationService;
import com.f4.fqs.queue_manage.infrastructure.aop.AuthorizationRequired;
import com.f4.fqs.queue_manage.presentation.request.BookReservationRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.OffsetDateTime;
import java.util.List;

import static com.f4.fqs.commons.domain.response.ResponseUtil.createSuccessResponse;
import static com.f4.fqs.queue_manage.presentation.controller.QueueController.TENANT_ID_HEADER;
import static com.f4.fqs.queue_manage.presentation.controller.QueueController.USER_ID_HEADER;

/**
 * 공유 티어 예약 API. 시각은 ISO-8601 + 오프셋으로 받고 UTC 로 돌려줘요.
 * 게이트웨이의 기존 라우트(/api/queue/**)를 그대로 타도록 /api/queue/reservations 아래에 둬요.
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/queue/reservations")
public class ReservationController {

    private final ReservationService reservationService;

    @AuthorizationRequired({"ROLE_ROOT"})
    @PostMapping
    public ResponseEntity<ResponseBody<BookReservationResponse>> book(
            @RequestBody @Valid BookReservationRequest request,
            @RequestHeader(TENANT_ID_HEADER) Long tenantId,
            @RequestHeader(USER_ID_HEADER) Long userId) {

        return ResponseEntity.ok(createSuccessResponse(reservationService.book(request, tenantId, userId)));
    }

    @AuthorizationRequired({"ROLE_ROOT"})
    @GetMapping
    public ResponseEntity<ResponseBody<List<ReservationResponse>>> getReservations(
            @RequestHeader(TENANT_ID_HEADER) Long tenantId) {

        return ResponseEntity.ok(createSuccessResponse(reservationService.getReservations(tenantId)));
    }

    @AuthorizationRequired({"ROLE_ROOT"})
    @DeleteMapping("/{reservationId}")
    public ResponseEntity<ResponseBody<ReservationResponse>> cancel(
            @PathVariable Long reservationId,
            @RequestHeader(TENANT_ID_HEADER) Long tenantId) {

        return ResponseEntity.ok(createSuccessResponse(reservationService.cancel(reservationId, tenantId)));
    }

    /** 예: {@code ?from=2027-01-10T00:00:00%2B09:00&to=2027-01-11T00:00:00%2B09:00} (+ 는 %2B 로 인코딩) */
    @AuthorizationRequired({"ROLE_ROOT"})
    @GetMapping("/availability")
    public ResponseEntity<ResponseBody<AvailabilityResponse>> availability(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to,
            @RequestHeader(TENANT_ID_HEADER) Long tenantId) {

        return ResponseEntity.ok(createSuccessResponse(
                reservationService.availability(from.toInstant(), to.toInstant(), tenantId)));
    }
}
