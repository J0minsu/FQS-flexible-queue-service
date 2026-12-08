package com.f4.fqs.gateway.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import javax.crypto.SecretKey;
import java.util.Base64;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 게이트웨이 인증 필터.
 *
 * <ul>
 *   <li>큐 데이터 API(/{queueId}/queue/{add|consume|ranks}) 는 {@value #SECRET_KEY_HEADER} 헤더로만 인증하며,
 *       secretKey 가 경로의 queueId 에 실제로 발급된 키인지까지 확인한다. 통과하면 X-Queue-Id / X-Tenant-Id 를 붙이고,
 *       라우팅에 쓸 큐 정보({@link QueueAccess})를 exchange 속성에 남긴다.</li>
 *   <li>그 외 API 는 Bearer JWT 로 인증하고, 검증된 사용자 정보를 X-User-Id / X-User-Roles / X-Tenant-Id 로 전달한다.</li>
 *   <li>클라이언트가 내부용 헤더를 위조해 보내지 못하도록 요청마다 먼저 제거한다.</li>
 *   <li>JWT 서명 키는 어떤 경우에도 하위 서비스로 전달하지 않는다.</li>
 * </ul>
 */
@Slf4j
public class GatewayAuthenticationFilter implements WebFilter {

    public static final String SECRET_KEY_HEADER = "X-Secret-Key";
    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String USER_ROLES_HEADER = "X-User-Roles";
    public static final String TENANT_ID_HEADER = "X-Tenant-Id";
    public static final String QUEUE_ID_HEADER = "X-Queue-Id";

    /** 예전 버전 게이트웨이가 JWT 서명 키를 실어 보내던 헤더. 외부에서 들어와도 제거한다. */
    private static final String LEGACY_INTERNAL_SECRET_HEADER = "X-SecretKey";

    private static final List<String> INTERNAL_HEADERS =
            List.of(USER_ID_HEADER, USER_ROLES_HEADER, TENANT_ID_HEADER, QUEUE_ID_HEADER, LEGACY_INTERNAL_SECRET_HEADER);

    /**
     * 큐 서버 라우트(Path=/{아무거나}/queue/...)에 걸리는 모양이지만 위 패턴이 아닌 경로. secretKey 인증을 피해서
     * JWT 만으로 큐 서버에 닿는 일이 없도록 여기서 404 로 끊어요. /api/queue/** 는 큐 관리 API 라서 제외해요.
     */
    private static final Pattern QUEUE_ROUTE_LIKE_PATH = Pattern.compile("^/+(?!api/)[^/]+/+queue(/.*)?$");

    private static final Pattern QUEUE_DATA_PATH = Pattern.compile("^/(\\d{1,18})/queue/(add|consume|ranks)$");

    private final List<String> whiteList;
    private final SecretKey jwtSigningKey;
    private final QueueAccessResolver queueAccessResolver;

    public GatewayAuthenticationFilter(List<String> whiteList,
                                       String base64JwtSecret,
                                       QueueAccessResolver queueAccessResolver) {
        this.whiteList = List.copyOf(whiteList);
        this.jwtSigningKey = Keys.hmacShaKeyFor(Base64.getDecoder().decode(base64JwtSecret));
        this.queueAccessResolver = queueAccessResolver;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerWebExchange sanitized = mutate(exchange, builder ->
                builder.headers(h -> INTERNAL_HEADERS.forEach(h::remove)));

        String path = sanitized.getRequest().getURI().getPath();

        if (whiteList.contains(path)) {
            return chain.filter(sanitized);
        }

        Matcher queuePath = QUEUE_DATA_PATH.matcher(path);
        if (queuePath.matches()) {
            return authenticateBySecretKey(sanitized, chain, Long.parseLong(queuePath.group(1)));
        }
        if (QUEUE_ROUTE_LIKE_PATH.matcher(path).matches()) {
            return reject(sanitized, HttpStatus.NOT_FOUND);
        }

        return authenticateByJwt(sanitized, chain);
    }

    private Mono<Void> authenticateBySecretKey(ServerWebExchange exchange, WebFilterChain chain, long queueId) {
        String secretKey = exchange.getRequest().getHeaders().getFirst(SECRET_KEY_HEADER);

        if (secretKey == null || secretKey.isBlank()) {
            return reject(exchange, HttpStatus.UNAUTHORIZED);
        }

        return queueAccessResolver.resolve(secretKey, queueId)
                .map(access -> {
                    exchange.getAttributes().put(QueueAccess.EXCHANGE_ATTRIBUTE, access);
                    // 큐 서버는 secretKey 가 필요 없으므로 고객 키를 내부로 흘려보내지 않는다.
                    return mutate(exchange, b -> b.headers(h -> {
                        h.remove(SECRET_KEY_HEADER);
                        h.set(QUEUE_ID_HEADER, String.valueOf(access.queueId()));
                        if (access.tenantId() != null) {
                            h.set(TENANT_ID_HEADER, access.tenantId());
                        }
                    }));
                })
                .flatMap(authorized -> chain.filter(authorized).thenReturn(true))
                .switchIfEmpty(Mono.defer(() -> {
                    log.info("Rejected queue request: secret key does not belong to queue [{}]", queueId);
                    return reject(exchange, HttpStatus.FORBIDDEN).thenReturn(false);
                }))
                .then();
    }

    private Mono<Void> authenticateByJwt(ServerWebExchange exchange, WebFilterChain chain) {
        String authHeader = exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION);

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            return reject(exchange, HttpStatus.FORBIDDEN);
        }

        Claims claims;
        try {
            claims = Jwts.parser()
                    .verifyWith(jwtSigningKey)
                    .build()
                    .parseSignedClaims(authHeader.substring(7))
                    .getPayload();
        } catch (JwtException | IllegalArgumentException e) {
            log.info("JWT validation failed: {}", e.getMessage());
            return reject(exchange, HttpStatus.UNAUTHORIZED);
        }

        Object id = claims.get("id");
        Object role = claims.get("role");
        if (id == null || role == null) {
            return reject(exchange, HttpStatus.UNAUTHORIZED);
        }

        Object tenantId = resolveTenantId(claims.get("tenantId"), id, role);
        return chain.filter(mutate(exchange, b -> {
            b.header(USER_ID_HEADER, id.toString())
                    .header(USER_ROLES_HEADER, role.toString());
            if (tenantId != null) {
                b.header(TENANT_ID_HEADER, tenantId.toString());
            }
        }));
    }

    /**
     * tenantId 클레임이 없는 예전 토큰도 ROOT 는 자기 id 가 곧 tenantId 라서 채워 줘요.
     * 예전 IAM 토큰은 소속 그룹을 알 수 없어서 헤더를 붙이지 않아요 (다시 로그인하면 생겨요).
     */
    private static Object resolveTenantId(Object tenantIdClaim, Object id, Object role) {
        if (tenantIdClaim != null) {
            return tenantIdClaim;
        }
        return "ROLE_ROOT".equals(role) ? id : null;
    }

    private static Mono<Void> reject(ServerWebExchange exchange, HttpStatus status) {
        exchange.getResponse().setStatusCode(status);
        return exchange.getResponse().setComplete();
    }

    private static ServerWebExchange mutate(ServerWebExchange exchange,
                                            java.util.function.Consumer<ServerHttpRequest.Builder> customizer) {
        ServerHttpRequest.Builder builder = exchange.getRequest().mutate();
        customizer.accept(builder);
        return exchange.mutate().request(builder.build()).build();
    }
}
