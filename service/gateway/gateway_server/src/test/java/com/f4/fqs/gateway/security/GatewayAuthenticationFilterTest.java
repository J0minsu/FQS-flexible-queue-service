package com.f4.fqs.gateway.security;

import com.f4.fqs.commons.domain.queue.QueueTier;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayAuthenticationFilterTest {

    // 테스트 전용 키 (64 bytes)
    private static final String JWT_SECRET = Base64.getEncoder().encodeToString(
            "test-only-jwt-signing-key-0123456789-test-only-jwt-signing-key!!".getBytes());

    private static final String KEY_A = "secret-of-queue-a";

    /** 큐 10 에는 KEY_A 만 유효하다. 큐 10 은 tenant 7 의 큐다. */
    private final QueueAccessResolver resolver = (secretKey, queueId) ->
            KEY_A.equals(secretKey) && queueId == 10L
                    ? Mono.just(new QueueAccess(10L, "7", QueueTier.SHARED, ""))
                    : Mono.empty();

    private GatewayAuthenticationFilter filter;
    private AtomicReference<ServerHttpRequest> forwarded;
    private WebFilterChain chain;

    @BeforeEach
    void setUp() {
        filter = new GatewayAuthenticationFilter(List.of("/auth/login/root"), JWT_SECRET, resolver);
        forwarded = new AtomicReference<>();
        chain = exchange -> {
            forwarded.set(exchange.getRequest());
            return Mono.empty();
        };
    }

    private ServerWebExchange run(MockServerHttpRequest.BaseBuilder<?> request) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request.build());
        filter.filter(exchange, chain).block();
        return exchange;
    }

    @Test
    void SDK가_보내는_X_Secret_Key_헤더로_자기_큐를_호출하면_통과한다() {
        ServerWebExchange exchange = run(MockServerHttpRequest.post("/10/queue/add").header("X-Secret-Key", KEY_A));

        assertThat(forwarded.get()).isNotNull();
        assertThat(forwarded.get().getHeaders().getFirst("X-Queue-Id")).isEqualTo("10");
        assertThat(forwarded.get().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("7");
        assertThat((Object) exchange.getAttribute(QueueAccess.EXCHANGE_ATTRIBUTE)).isNotNull();
        // 고객 secretKey 와 JWT 서명 키는 큐 서버로 전달되지 않는다.
        assertThat(forwarded.get().getHeaders().containsKey("X-Secret-Key")).isFalse();
        assertThat(forwarded.get().getHeaders().containsKey("X-SecretKey")).isFalse();
    }

    @Test
    void 다른_고객의_큐를_내_secretKey로_호출하면_403() {
        MockServerWebExchange exchange = (MockServerWebExchange) run(MockServerHttpRequest.post("/11/queue/consume").header("X-Secret-Key", KEY_A));

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(exchange.getResponse().getHeaders().getContentType()).hasToString("application/json");
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("GATEWAY_002");
    }

    @Test
    void 예전_헤더이름_secretKey는_더이상_인증수단이_아니다() {
        ServerWebExchange exchange = run(MockServerHttpRequest.get("/10/queue/ranks").header("secretKey", KEY_A));

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void 큐_데이터_API는_JWT만으로는_호출할_수_없다() {
        ServerWebExchange exchange = run(MockServerHttpRequest.post("/11/queue/consume")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(1L, "ROLE_ROOT")));

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void 숫자가_아닌_큐_경로는_JWT가_있어도_큐_서버로_보내지_않는다() {
        for (String path : List.of("/queue-a/queue/add", "/abc/queue/ranks", "/10/queue/add/", "/10/queue/other")) {
            forwarded.set(null);
            ServerWebExchange exchange = run(MockServerHttpRequest.post(path)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(1L, "ROLE_ROOT")));

            assertThat(forwarded.get()).as(path).isNull();
            assertThat(exchange.getResponse().getStatusCode()).as(path).isEqualTo(HttpStatus.NOT_FOUND);
        }
    }

    @Test
    void 클라이언트가_위조한_X_Queue_Id는_제거된다() {
        run(MockServerHttpRequest.get("/api/queue")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(7L, "ROLE_ROOT"))
                .header("X-Queue-Id", "999"));

        assertThat(forwarded.get().getHeaders().containsKey("X-Queue-Id")).isFalse();
    }

    @Test
    void 유효한_JWT는_사용자정보_헤더를_붙여_전달한다() {
        run(MockServerHttpRequest.post("/api/queue")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(7L, "ROLE_ROOT")));

        HttpHeaders headers = forwarded.get().getHeaders();
        assertThat(headers.getFirst("X-User-Id")).isEqualTo("7");
        assertThat(headers.getFirst("X-User-Roles")).isEqualTo("ROLE_ROOT");
        assertThat(headers.containsKey("X-SecretKey")).isFalse();
    }

    @Test
    void IAM_토큰은_소속_그룹의_tenantId_를_전달한다() {
        run(MockServerHttpRequest.get("/api/queue")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(9L, 7L, "ROLE_IAM")));

        HttpHeaders headers = forwarded.get().getHeaders();
        assertThat(headers.getFirst("X-User-Id")).isEqualTo("9");
        assertThat(headers.getFirst("X-Tenant-Id")).isEqualTo("7");
    }

    @Test
    void tenantId_클레임이_없는_예전_ROOT_토큰은_id_를_tenantId_로_쓴다() {
        run(MockServerHttpRequest.get("/api/queue")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(7L, "ROLE_ROOT")));

        assertThat(forwarded.get().getHeaders().getFirst("X-Tenant-Id")).isEqualTo("7");
    }

    @Test
    void tenantId_클레임이_없는_예전_IAM_토큰은_tenantId_헤더를_붙이지_않는다() {
        run(MockServerHttpRequest.get("/api/queue")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(9L, "ROLE_IAM")));

        assertThat(forwarded.get().getHeaders().containsKey("X-Tenant-Id")).isFalse();
    }

    @Test
    void 클라이언트가_위조한_내부헤더는_제거된다() {
        run(MockServerHttpRequest.post("/api/queue")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(7L, "ROLE_IAM"))
                .header("X-User-Id", "1")
                .header("X-User-Roles", "ROLE_ROOT")
                .header("X-Tenant-Id", "1")
                .header("X-SecretKey", "forged"));

        HttpHeaders headers = forwarded.get().getHeaders();
        assertThat(headers.get("X-User-Id")).containsExactly("7");
        assertThat(headers.get("X-User-Roles")).containsExactly("ROLE_IAM");
        assertThat(headers.containsKey("X-Tenant-Id")).isFalse();
        assertThat(headers.containsKey("X-SecretKey")).isFalse();
    }

    @Test
    void 화이트리스트_경로에서도_위조된_내부헤더는_제거된다() {
        run(MockServerHttpRequest.post("/auth/login/root").header("X-User-Roles", "ROLE_ROOT"));

        assertThat(forwarded.get()).isNotNull();
        assertThat(forwarded.get().getHeaders().containsKey("X-User-Roles")).isFalse();
    }

    @Test
    void 잘못된_서명의_JWT는_401() {
        String forged = Jwts.builder()
                .claim("id", 1L).claim("role", "ROLE_ROOT")
                .signWith(Keys.hmacShaKeyFor("another-key-another-key-another-key-another-key!!!!!!!!!!!!!!!!!".getBytes()))
                .compact();

        ServerWebExchange exchange = run(MockServerHttpRequest.get("/api/queue")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + forged));

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void 인증정보가_없으면_401과_원인을_담은_본문() {
        MockServerWebExchange exchange = (MockServerWebExchange) run(MockServerHttpRequest.get("/api/queue"));

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("\"success\":\"false\"", "GATEWAY_003");
    }

    @Test
    void 관리_포트로_들어온_요청은_인증_없이_통과한다() {
        GatewayAuthenticationFilter withMgmt =
                new GatewayAuthenticationFilter(List.of(), JWT_SECRET, resolver, 19191);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/actuator/prometheus")
                .localAddress(new InetSocketAddress("127.0.0.1", 19191)).build());

        withMgmt.filter(exchange, chain).block();

        assertThat(forwarded.get()).isNotNull();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void 관리_포트를_열어도_본_포트의_actuator_는_그대로_막는다() {
        GatewayAuthenticationFilter withMgmt =
                new GatewayAuthenticationFilter(List.of(), JWT_SECRET, resolver, 19191);
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/actuator/prometheus")
                .localAddress(new InetSocketAddress("127.0.0.1", 19091)).build());

        withMgmt.filter(exchange, chain).block();

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void 관리_포트를_따로_열지_않았으면_포트와_상관없이_검사한다() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/actuator/prometheus")
                .localAddress(new InetSocketAddress("127.0.0.1", 19191)).build());

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    private static String token(Long id, Long tenantId, String role) {
        return Jwts.builder()
                .claim("id", id)
                .claim("tenantId", tenantId)
                .claim("role", role)
                .signWith(Keys.hmacShaKeyFor(Base64.getDecoder().decode(JWT_SECRET)))
                .compact();
    }

    private static String token(Long id, String role) {
        return Jwts.builder()
                .claim("id", id)
                .claim("role", role)
                .signWith(Keys.hmacShaKeyFor(Base64.getDecoder().decode(JWT_SECRET)))
                .compact();
    }
}
