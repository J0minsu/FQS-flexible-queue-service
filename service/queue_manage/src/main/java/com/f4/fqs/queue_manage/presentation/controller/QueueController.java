package com.f4.fqs.queue_manage.presentation.controller;

import com.f4.fqs.commons.domain.response.ResponseBody;
import com.f4.fqs.queue_manage.application.response.CloseQueueResponse;
import com.f4.fqs.queue_manage.application.response.CreateQueueResponse;
import com.f4.fqs.queue_manage.application.response.QueueInfo;
import com.f4.fqs.queue_manage.application.service.QueueService;
import com.f4.fqs.queue_manage.infrastructure.aop.AuthorizationRequired;
import com.f4.fqs.queue_manage.presentation.request.CreateQueueRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.f4.fqs.commons.domain.response.ResponseUtil.createSuccessResponse;

/**
 * 큐 관리 API. 게이트웨이가 JWT 를 검증한 뒤 X-User-Id, X-User-Roles, X-Tenant-Id 를 붙여서 보내요.
 * 큐의 주인은 tenant 라서 소유 확인은 X-Tenant-Id 로 해요.
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/queue")
public class QueueController {

    static final String TENANT_ID_HEADER = "X-Tenant-Id";
    static final String USER_ID_HEADER = "X-User-Id";

    private final QueueService queueService;

    @AuthorizationRequired({"ROLE_ROOT"})
    @PostMapping
    public ResponseEntity<ResponseBody<CreateQueueResponse>> createQueue(
            @RequestBody @Valid CreateQueueRequest request,
            @RequestHeader(TENANT_ID_HEADER) Long tenantId,
            @RequestHeader(USER_ID_HEADER) Long userId) {

        return ResponseEntity.ok(createSuccessResponse(queueService.createQueue(request, tenantId, userId)));
    }

    @AuthorizationRequired({"ROLE_ROOT"})
    @GetMapping
    public ResponseEntity<ResponseBody<List<QueueInfo>>> getQueues(
            @RequestHeader(TENANT_ID_HEADER) Long tenantId) {

        return ResponseEntity.ok(createSuccessResponse(queueService.getQueues(tenantId)));
    }

    @AuthorizationRequired({"ROLE_ROOT"})
    @PatchMapping("/{queueId}/close")
    public ResponseEntity<ResponseBody<CloseQueueResponse>> closeQueue(
            @PathVariable Long queueId,
            @RequestHeader(TENANT_ID_HEADER) Long tenantId) {

        return ResponseEntity.ok(createSuccessResponse(queueService.closeQueue(queueId, tenantId)));
    }
}
