package com.f4.fqs.gateway.routing;

import com.f4.fqs.commons.domain.queue.QueueTier;
import com.f4.fqs.gateway.security.QueueAccess;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.ReactiveLoadBalancerClientFilter;
import org.springframework.cloud.gateway.filter.RouteToRequestUrlFilter;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.cloud.gateway.support.ServerWebExchangeUtils.GATEWAY_REQUEST_URL_ATTR;

class DedicatedQueueRoutingFilterTest {

    private final DedicatedQueueRoutingFilter filter = new DedicatedQueueRoutingFilter();
    private final GatewayFilterChain chain = exchange -> Mono.empty();

    private URI route(QueueAccess access) {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/20/queue/add?x=1").build());
        exchange.getAttributes().put(GATEWAY_REQUEST_URL_ATTR, URI.create("lb://queue-service/20/queue/add?x=1"));
        if (access != null) {
            exchange.getAttributes().put(QueueAccess.EXCHANGE_ATTRIBUTE, access);
        }
        filter.filter(exchange, chain).block();
        return exchange.getAttribute(GATEWAY_REQUEST_URL_ATTR);
    }

    @Test
    void 전용_티어_큐는_고객_주소로_보낸다() {
        URI target = route(new QueueAccess(20, "7", QueueTier.DEDICATED, "http://queue.tenant-7.svc:19096"));

        assertThat(target).isEqualTo(URI.create("http://queue.tenant-7.svc:19096/20/queue/add?x=1"));
    }

    @Test
    void 공유_티어_큐와_큐_정보가_없는_요청은_기본_라우트를_그대로_쓴다() {
        assertThat(route(new QueueAccess(20, "7", QueueTier.SHARED, ""))).isEqualTo(URI.create("lb://queue-service/20/queue/add?x=1"));
        assertThat(route(null)).isEqualTo(URI.create("lb://queue-service/20/queue/add?x=1"));
    }

    @Test
    void 로드밸런서_필터보다_먼저_돈다() {
        assertThat(filter.getOrder())
                .isGreaterThan(RouteToRequestUrlFilter.ROUTE_TO_URL_FILTER_ORDER)
                .isLessThan(ReactiveLoadBalancerClientFilter.LOAD_BALANCER_CLIENT_FILTER_ORDER);
    }
}
