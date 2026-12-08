-- 공유 티어 예약 (백로그 D1, D3). hbm2ddl.auto=update 도 같은 테이블을 만들지만, 운영 DB 에는 이 SQL 을 써요.
-- 시각 컬럼은 모두 UTC 벽시계 값이에요 (DATETIME, 시간대 변환 없음).

CREATE TABLE IF NOT EXISTS reservations (
    reservation_id          BIGINT       NOT NULL AUTO_INCREMENT,
    tenant_id               BIGINT       NOT NULL,
    created_by              BIGINT       NOT NULL,
    queue_id                BIGINT       NOT NULL,
    package_size            VARCHAR(4)   NOT NULL,
    units                   INT          NOT NULL,
    start_at_utc            DATETIME(6)  NOT NULL,
    end_at_utc              DATETIME(6)  NOT NULL,
    admission_close_at_utc  DATETIME(6)  NOT NULL,
    status                  VARCHAR(20)  NOT NULL,
    cancelled_at_utc        DATETIME(6)  NULL,
    created_at              DATETIME(6)  NULL,
    updated_at              DATETIME(6)  NULL,
    PRIMARY KEY (reservation_id),
    UNIQUE KEY uk_reservations_queue (queue_id),
    KEY idx_reservations_tenant (tenant_id),
    KEY idx_reservations_start (start_at_utc)
);

-- 15분 버킷 용량 장부. owner_id 0 = 공유 티어 전체, 그 외 = tenantId.
-- 예약은 "used_units + 요청량 <= 한도" 조건부 UPDATE 로만 차감해요 (CapacityLedger).
CREATE TABLE IF NOT EXISTS capacity_buckets (
    owner_id      BIGINT       NOT NULL,
    bucket_start  DATETIME(6)  NOT NULL,
    used_units    INT          NOT NULL DEFAULT 0,
    PRIMARY KEY (owner_id, bucket_start)
);
