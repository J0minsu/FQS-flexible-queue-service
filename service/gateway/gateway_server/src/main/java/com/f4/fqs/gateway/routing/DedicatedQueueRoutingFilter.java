package com.f4.fqs.gateway.routing;

import com.f4.fqs.gateway.security.QueueAccess;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.RouteToRequestUrlFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Mono;

import java.net.URI;

import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR;

/**
 * 큐 데이터 API 의 라우팅. 기본 라우트는 공유 티어 큐 서버 풀(lb://queue-service)이고,
 * 인증 필터가 찾아 둔 큐가 전용 티어(DEDICATED)면 목적지만 그 고객의 주소로 바꿔요.
 * <p>
 * 큐마다 라우트를 만들지 않아서 큐가 늘어도 라우트 테이블과 갱신 API 가 필요 없어요.
 * 순서: RouteToRequestUrlFilter(lb://queue-service/... 를 만듦) 다음, 로드밸런서 필터 전.
 */
@Component
public class DedicatedQueueRoutingFilter implements GlobalFilter, Ordered {

    static final int ORDER = RouteToRequestUrlFilter.ROUTE_TO_URL_FILTER_ORDER + 1;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Object attribute = exchange.getAttribute(QueueAccess.EXCHANGE_ATTRIBUTE);
        URI routed = exchange.getAttribute(GATEWAY_REQUEST_URL_ATTR);

        if (attribute instanceof QueueAccess access && access.isDedicated() && routed != null) {
            URI endpoint = URI.create(access.endpoint());
            URI target = UriComponentsBuilder.fromUri(routed)
                    .scheme(endpoint.getScheme())
                    .host(endpoint.getHost())
                    .port(endpoint.getPort())
                    .build(true)
                    .toUri();
            exchange.getAttributes().put(GATEWAY_REQUEST_URL_ATTR, target);
        }
        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
