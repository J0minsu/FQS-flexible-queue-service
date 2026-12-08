package com.f4.fqs.queue.application.response;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RankResponseTest {

    @ParameterizedTest(name = "앞에 {0}명이면 {1}초 뒤에 다시 조회")
    @CsvSource({"0,2", "100,2", "101,5", "1000,5", "1001,10", "150000,10"})
    void 순번이_멀수록_폴링_간격이_길어진다(long rank, int expected) {
        RankResponse response = RankResponse.waiting(rank);

        assertThat(response.status()).isEqualTo(RankResponse.Status.WAITING);
        assertThat(response.rank()).isEqualTo(rank);
        assertThat(response.pollAfterSeconds()).isEqualTo(expected);
    }

    @Test
    void 입장한_사용자는_더_조회할_필요가_없다() {
        RankResponse response = RankResponse.admitted();

        assertThat(response.status()).isEqualTo(RankResponse.Status.ADMITTED);
        assertThat(response.pollAfterSeconds()).isZero();
    }
}
