package com.f4.fqs.commons.domain.queue;

/** 공유 클러스터(예약제) 와 고객 전용 독립 인스턴스. 고객은 같은 API 를 쓰고 게이트웨이가 티어에 따라 보내요. */
public enum QueueTier {
    SHARED,
    DEDICATED
}
