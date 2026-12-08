package com.f4.fqs.queue.presentation.controller;

import com.f4.fqs.commons.domain.response.ResponseBody;
import com.f4.fqs.commons.domain.response.ResponseUtil;
import com.f4.fqs.queue.application.response.RankResponse;
import com.f4.fqs.queue.application.service.QueueService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.util.List;

import static com.f4.fqs.commons.domain.response.ResponseUtil.createSuccessResponse;

/**
 * 큐 데이터 API. 게이트웨이가 secretKey 로 "이 키가 경로의 queueId 에 발급된 키인지" 확인한 뒤에만 여기로 와요.
 */
@RequiredArgsConstructor
@RestController
@RequestMapping("/{queueId}/queue")
public class QueueController {

    /** 게이트웨이가 secretKey 를 확인한 뒤 붙여요. 클라이언트가 보낸 같은 이름의 헤더는 게이트웨이가 지워요. */
    static final String TENANT_ID_HEADER = "X-Tenant-Id";

    private final QueueService queueService;

    @PostMapping("/add")
    public Mono<ResponseEntity<ResponseBody<String>>> createUserIdAndAddOnQueue(
            @PathVariable long queueId,
            @RequestHeader(value = TENANT_ID_HEADER, required = false) Long tenantId) {

        return queueService.createUserIdAndAddOnQueue(tenantId, queueId)
                .map(ResponseUtil::createSuccessResponse)
                .map(ResponseEntity::ok);
    }

    @PostMapping("/consume")
    public Mono<ResponseEntity<ResponseBody<List<String>>>> consumeQueue(
            @PathVariable long queueId,
            @RequestParam(defaultValue = "1") int size,
            @RequestHeader(value = TENANT_ID_HEADER, required = false) Long tenantId) {

        return queueService.consume(tenantId, queueId, size)
                .map(response -> ResponseEntity.ok(createSuccessResponse(response)));
    }

    @GetMapping("/ranks")
    public Mono<ResponseEntity<ResponseBody<RankResponse>>> getRank(
            @PathVariable long queueId,
            @RequestParam String identifier) {

        return queueService.getCurrentOrder(queueId, identifier)
                .map(response -> ResponseEntity.ok(createSuccessResponse(response)));
    }
}
