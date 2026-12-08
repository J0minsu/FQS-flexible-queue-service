-- 멀티 큐 전환 (queue_manage): queues 테이블 구조가 바뀌어요.
--
-- 예전 큐는 큐마다 컨테이너와 포트를 가졌고 secretKey 원문을 저장했어요. 새 구조는
-- tenant_id, secret_key_hash, status, tier, max_waiting 만 둬요. 예전 행은 옮길 수 없어서
-- (secretKey 원문을 다시 만들 수 없고, 컨테이너도 더 이상 띄우지 않아요) 테이블을 지우고 새로 만들어요.
-- hbm2ddl.auto=update 는 예전 NOT NULL 컬럼(spring_port 등)을 지우지 않아서 그대로 두면 INSERT 가 실패해요.
--
-- 실행: queue_manage 를 새 버전으로 띄우기 전에 한 번.
-- 주의: 예전에 만든 큐와 secretKey 는 모두 사라져요. 고객(테스트 계정)은 큐를 새로 만들어야 해요.

DROP TABLE IF EXISTS queues;

-- 예전 queue_manage 가 Redis 에 남긴 값도 지워요 (redis-cli 에서):
--   예전 라우트: route:*        →  redis-cli --scan --pattern 'route:*' | xargs -r redis-cli del
--   예전 secretKey Set: 키 이름이 secretKey 원문이라 패턴이 없어요. 개발 Redis 라면 FLUSHDB 가 가장 간단해요.
--   예전 큐 서버의 대기열: 키 'queue' (단일 ZSET) → redis-cli del queue
