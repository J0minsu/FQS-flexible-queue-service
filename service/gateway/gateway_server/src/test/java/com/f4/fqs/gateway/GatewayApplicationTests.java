package com.f4.fqs.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "service.jwt.secret-key=" + GatewayApplicationTests.TEST_JWT_SECRET)
class GatewayApplicationTests {

	// 테스트 전용 키예요. 운영 키는 환경변수 JWT_SECRET_KEY 로만 주입해요.
	static final String TEST_JWT_SECRET = "abababababababababababababababababababababababababababababababababababababababababababababababababababababababababababababababab";

	@Test
	void contextLoads() {
	}

}
