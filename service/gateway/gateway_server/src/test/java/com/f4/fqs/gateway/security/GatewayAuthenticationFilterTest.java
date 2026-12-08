package com.f4.fqs.gateway.security;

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

import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class GatewayAuthenticationFilterTest {

    // 테스트 전용 키 (64 bytes)
    private static final String JWT_SECRET = Base64.getEncoder().encodeToString(
            "test-only-jwt-signing-key-0123456789-test-only-jwt-signing-key!!".getBytes());

    private static final String KEY_A = "secret-of-queue-a";

    /** queue-a 에는 KEY_A 만 유효하다. */
    private final QueueSecretKeyValidator validator =
            (secretKey, queueName) -> Mono.just(KEY_A.equals(secretKey) && "queue-a".equals(queueName));

    private GatewayAuthenticationFilter filter;
    private AtomicReference<ServerHttpRequest> forwarded;
    private WebFilterChain chain;

    @BeforeEach
    void setUp() {
        filter = new GatewayAuthenticationFilter(List.of("/auth/login/root"), JWT_SECRET, validator);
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
        run(MockServerHttpRequest.post("/queue-a/queue/add").header("X-Secret-Key", KEY_A));

        assertThat(forwarded.get()).isNotNull();
        // 고객 secretKey 와 JWT 서명 키는 큐 서버로 전달되지 않는다.
        assertThat(forwarded.get().getHeaders().containsKey("X-Secret-Key")).isFalse();
        assertThat(forwarded.get().getHeaders().containsKey("X-SecretKey")).isFalse();
    }

    @Test
    void 다른_고객의_큐를_내_secretKey로_호출하면_403() {
        ServerWebExchange exchange = run(MockServerHttpRequest.post("/queue-b/queue/consume").header("X-Secret-Key", KEY_A));

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void 예전_헤더이름_secretKey는_더이상_인증수단이_아니다() {
        ServerWebExchange exchange = run(MockServerHttpRequest.get("/queue-a/queue/ranks").header("secretKey", KEY_A));

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void 큐_데이터_API는_JWT만으로는_호출할_수_없다() {
        ServerWebExchange exchange = run(MockServerHttpRequest.post("/queue-b/queue/consume")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(1L, "ROLE_ROOT")));

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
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
    void 인증정보가_없으면_403() {
        ServerWebExchange exchange = run(MockServerHttpRequest.get("/api/queue"));

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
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
