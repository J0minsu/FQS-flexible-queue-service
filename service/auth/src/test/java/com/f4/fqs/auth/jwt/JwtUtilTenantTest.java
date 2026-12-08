package com.f4.fqs.auth.jwt;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

class JwtUtilTenantTest {

    private static final String KEY = "ab".repeat(64);

    @Test
    void 토큰에_tenantId_클레임을_넣는다() {
        JwtUtil jwtUtil = new JwtUtil(KEY);
        ReflectionTestUtils.setField(jwtUtil, "issuer", "auth-service");
        ReflectionTestUtils.setField(jwtUtil, "accessExpiration", 60_000L);

        String token = jwtUtil.createAccessToken(9L, 7L, "iam@f4.com", "ROLE_IAM").substring("Bearer ".length());

        Claims claims = Jwts.parser().verifyWith(Keys.hmacShaKeyFor(Decoders.BASE64URL.decode(KEY))).build()
                .parseSignedClaims(token).getPayload();
        assertThat(claims.get("id", Long.class)).isEqualTo(9L);
        assertThat(claims.get("tenantId", Long.class)).isEqualTo(7L);
    }
}
