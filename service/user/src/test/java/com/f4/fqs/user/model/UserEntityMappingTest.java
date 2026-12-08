package com.f4.fqs.user.model;

import jakarta.persistence.Column;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DB 없이 매핑 규칙만 확인해요.
 * - email 은 unique: existsByEmail 확인과 저장 사이에 끼어든 동시 가입을 DB 가 막아요
 * - role 은 문자열 저장: enum 순서를 바꿔도 기존 데이터의 의미가 바뀌지 않아요
 */
class UserEntityMappingTest {

    @ParameterizedTest
    @ValueSource(classes = {RootUser.class, IAMUser.class})
    void email_은_unique_이고_role_은_문자열로_저장한다(Class<?> entity) throws Exception {
        assertThat(entity.getDeclaredField("email").getAnnotation(Column.class).unique()).isTrue();
        assertThat(entity.getDeclaredField("role").getAnnotation(Enumerated.class).value()).isEqualTo(EnumType.STRING);
    }
}
