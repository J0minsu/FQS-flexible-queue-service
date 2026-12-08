package com.f4.fqs.queue.application.response;

/**
 * 순번 조회 응답.
 *
 * @param status           {@code WAITING} 이면 아직 줄에 있고, {@code ADMITTED} 면 입장 처리됐어요.
 * @param rank             내 앞에 있는 사람 수 (0 이면 맨 앞). 입장했으면 0.
 * @param pollAfterSeconds 다음 조회까지 기다릴 시간. 앞에 사람이 많을수록 길어요. 입장했으면 0 (더 조회할 필요 없음).
 */
public record RankResponse(Status status, long rank, int pollAfterSeconds) {

    public enum Status { WAITING, ADMITTED }

    /** 순번이 이 값 이하면 2초마다 (곧 차례가 와서 빨리 알아야 해요). */
    static final long NEAR_RANK = 100;
    /** 순번이 이 값 이하면 5초마다, 넘으면 10초마다. */
    static final long MIDDLE_RANK = 1_000;

    public static RankResponse waiting(long rank) {
        return new RankResponse(Status.WAITING, rank, pollAfterSeconds(rank));
    }

    public static RankResponse admitted() {
        return new RankResponse(Status.ADMITTED, 0, 0);
    }

    /**
     * 적응형 폴링 간격 (결정: 100 이하 2초, 1,000 이하 5초, 그 외 10초).
     * 뒤쪽 대기자 대부분이 10초 간격으로 물러나서, 순번 조회 요청이 대기자 수에 비례해 폭증하지 않아요.
     */
    static int pollAfterSeconds(long rank) {
        if (rank <= NEAR_RANK) return 2;
        if (rank <= MIDDLE_RANK) return 5;
        return 10;
    }
}
