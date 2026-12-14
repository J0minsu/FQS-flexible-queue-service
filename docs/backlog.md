# FQS 작업 목록과 우선순위 (초안)

> 최종 수정: 2026-12-08 · 상태: **우선순위 확정, P0·P1 코드 완료 (PR #3~#8 리뷰 대기)**
>
> ID 옆 ✅ 는 PR 로 올라간 항목이에요. 어느 PR 인지는 맨 아래 [이미 끝난 것](#이미-끝난-것)에 있어요.
>
> 할 수 있는 일을 **전부** 한 줄씩 나열하고 우선순위를 제안한 문서예요. 우선순위가 확정되면 이걸 바탕으로 [roadmap.md](./roadmap.md)를 단계별 계획으로 다시 써요.
>
> 출처: [feature-analysis.md](./analysis/feature-analysis.md)(이하 `§N`), [architecture.md](./ideation/architecture.md)의 결정 로그, [provisioning.md](./ideation/provisioning.md), 기존 로드맵 초안.

## 읽는 법

**분류**

| 표시 | 뜻 |
| --- | --- |
| 🧹 정리 | 버그, 보안 구멍, 죽은 코드, 낡은 문서 |
| 🧩 미구현 | 설계에는 있는데 코드에 없는 기능 |
| 🔧 개선 | 동작은 하지만 구조나 품질을 바꾸는 것 |

**규모** S = 반나절 이하 · M = 1~3일 · L = 1주 이상 (대략이에요)

**멀티 큐 후** = 큐 서버를 "서버 1대 = 큐 1개"에서 멀티 큐로 바꾸고(C1), 큐 생성을 컨테이너 기동에서 키 등록으로 바꾼 뒤(B10)에도 이 코드가 남는지예요.
- **남음**: 지금 고쳐도 버려지지 않아요
- **사라짐**: 코드째 지워져요. 고치면 헛수고예요
- **대체**: 다른 항목이 새로 만들면서 해결해요

**제안 우선순위**

| 등급 | 뜻 |
| --- | --- |
| **P0** | 지금 바로. 보안이나 데이터 위험이 있고, 작고, 멀티 큐 후에도 남는 것 |
| **P1** | 토대. 멀티 큐 전환 자체와, 그 직전·직후에 꼭 있어야 하는 것. 다른 항목 여러 개를 막고 있어요 |
| **P2** | 핵심 기능. 설계 문서가 목표로 하는 기능 (예약, 아카이브, SDK 2차, k8s, 전용 티어) |
| **P3** | 나중. 의존하는 게 없거나, 아직 결정이 안 된 것 |
| **⛔** | 고치지 않음. 다른 항목이 코드째 지워요 |

---

## A. 인증, 보안 (gateway, auth, user)

| ID | 분류 | 항목 | 모듈 | 선행 | 규모 | 멀티 큐 후 | 제안 | 이유 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| A1 ✅ | 🧹 | JWT 서명 키가 yml 4곳에 평문 커밋. 환경변수로 빼고 키 교체 | auth, gateway | - | S | 남음 | **P0** | Git 히스토리에 이미 노출. 환경변수 방식은 Vault 이후에도 그대로 써요 |
| A2 ✅ | 🧹 | 디스커버리 로케이터가 `/USER-SERVICE/**`로 user 내부 API를 노출. 토큰만 있으면 남의 그룹에 IAM 생성 가능 [추정] (§8) | gateway | - | S | 남음 (Eureka 쓰는 동안) | **P0** | 설정 한 줄로 막히는 실제 권한 우회 |
| A3 ✅ | 🔧 | JWT에 `tenantId` 클레임, 게이트웨이가 `X-Tenant-Id` 전달 | auth, gateway | - | S | 남음 | **P1** | 예약, 이벤트 키, 전용 Namespace가 모두 이 식별자를 써요 |
| A4 ✅ | 🔧 | secretKey를 해시로 저장, Redis를 `secret:{hash} → {queueId, tenantId, tier, status}`로 (인증과 라우팅을 한 번에 조회) | queue_manage, gateway | C1 | M | 남음 | **P1** | 라우팅 테이블(B11)과 같은 자료구조라 같이 만들어요 |
| A5 ✅ | 🧹 | `closeQueue`에 ROLE_ROOT 검사가 실제로 안 걸림 (§4) | queue_manage | - | S | 남음 | P1 | 소유권 검사가 있어 피해는 없지만, 붙여 둔 보호가 동작 안 하는 상태 |
| A6 ✅ | 🧹 | `createIAM`에 `@Valid` 누락 (§2) | auth | - | S | 남음 | P1 | 한 단어. 입력 검증이 통째로 꺼져 있어요 |
| A7 ✅ | 🧹 | 가입 이메일에 unique 제약 없음, 동시 가입 시 중복 계정 (§1) | user | - | S | 남음 | P1 | 데이터가 쌓이기 전에 |
| A8 ✅ | 🧹 | `role`이 숫자(ordinal)로 저장됨. `@Enumerated(STRING)`으로 | user | - | S | 남음 | P1 | A7과 같이. 나중에 바꾸면 마이그레이션이 필요해요 |
| A9 | 🔧 | user에 예외 핸들러 없음, auth가 모든 원인을 "가입 중 문제 발생" 하나로 뭉갬 (§1) | user, auth | - | S | 남음 | P2 | 디버깅과 사용자 안내가 불편하지만 기능은 돌아요 |
| A10 | 🔧 | 게이트웨이 거절(401, 403)에 응답 본문이 없음 | gateway | - | S | 남음 | P2 | SDK가 원인을 구분하려면 필요 (F9와 같이) |
| A11 | 🧩 | 큐별 rate limit (`RequestRateLimiter`), 시끄러운 이웃 방지 | gateway | B11 | M | 남음 | P2 | 공유 티어를 여러 고객이 같이 쓰기 시작할 때 필요 |
| A12 ✅ | 🧹 | 죽은 라우트와 미사용 클래스 (`/api/user/**`, `temporary-queue`, `RedisService`, `CacheConfig`, `UserDto`, 로케이터 중복 빈) | gateway | - | S | 대부분 사라짐 | P1 | B11에서 라우팅을 갈아엎을 때 같이 치워요 |
| A13 | 🧹 | `/routes/refresh-routes`가 인증 없이 열림 | gateway | - | S | 사라짐 | ⛔ | B11에서 `route:*` 동적 라우트 자체가 없어져요 |
| A14 | 🧹 | `/api/queue/validate`에 헤더가 없으면 500 | queue_manage | - | S | 남음 | P2 | 무해한 에러 코드 문제 |
| A15 | 🧹 | user-service 포트가 dev compose에서 호스트로 열림, 자체 인증 없음 | 인프라 | - | S | 대체 (H5) | ⛔ | k8s에서 ClusterIP로 바뀌면 구조적으로 사라져요. 외부 서버에 띄워 둔 상태라면 P0 |
| A16 | 🧩 | IAM 권한 모델 (IAM 토큰으로 쓸 수 있는 API가 없음, `groupName` 버려짐, 없는 그룹 500, 응답 래핑 불일치) (§2) | auth, user, queue_manage | A3 | M | 남음 | P3 | 다른 기능이 의존하지 않고, 권한 범위가 아직 미정 |
| A17 | 🧩 | 리프레시 토큰, 로그아웃, 토큰 폐기 | auth | - | M | 남음 | P3 | 포트폴리오 범위에서 우선순위 낮음 |

## B. 큐 생성, 종료, 라우팅 (queue_manage, gateway)

| ID | 분류 | 항목 | 모듈 | 선행 | 규모 | 멀티 큐 후 | 제안 | 이유 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| B1 ✅ | 🧹 | 큐 종료 때 `END_QUEUE` 대신 `START_QUEUE` 발행 (`QueueService:141`) | queue_manage | - | S | 남음 | **P0** | 한 줄. 아카이브(E4)의 트리거라 꼭 살아 있어야 해요 |
| B2 ✅ | 🔧 | 큐 상태 머신: `is_active` → `RESERVED → ACTIVE → CLOSING → ENDED` (전용은 `PROVISIONING`, `FAILED` 추가) | queue_manage | - | M | 남음 | **P1** | 예약 스케줄러(D2)와 전용 티어(H7)가 이 위에서 돌아요 |
| B10 ✅ | 🔧 | 큐 생성 = Redis에 메타 등록 (즉시). 컨테이너 기동 제거 | queue_manage | C1 | M | 남음 | **P1** | 포트 11개 한계가 사라지고, B3~B9가 코드째 정리돼요 |
| B11 ✅ | 🔧 | 게이트웨이 라우팅 테이블: 큐마다 동적 라우트 대신 필터 하나가 `queueId → tier, endpoint` 조회, `X-Queue-Id` 전달 | gateway | C1, A4 | M | 남음 | **P1** | 공유/전용 두 티어를 같은 API로 받는 핵심 장치 |
| B12 ✅ | 🧹 | 설정값 4종(`messageRetentionPeriod` 등)과 `expirationTime`이 저장만 되고 안 쓰임 (§3) | queue_manage | B10 | S | 대체 | P1 | B10 때 지우거나 의미 있는 상한값으로 교체 |
| B13 | 🧩 | 예약 종료 후 남은 대기자에게 "운영 종료" 응답 | queue, queue_manage | B2 | S | 남음 | P2 | 예약(D)과 같이 |
| B14 ✅ | 🧹 | 생성 응답 필드 오타 `secreteKey` | queue_manage | - | S | 남음 | P2 | API 호환이 깨지니 다른 API 변경과 묶어서 |
| B15 | 🔧 | 닫힌 큐 이름을 재사용할 수 없음 (unique 제약) | queue_manage | C1 | S | 남음 | P3 | queueId 기준으로 가면 거의 문제 안 돼요 |
| B3 🗑️ | 🧹 | `docker run` 실패를 삼키고 200과 secretKey를 돌려줌 | queue_manage | - | - | 사라짐 | ⛔ | B10에서 `DockerService` 삭제 |
| B4 🗑️ | 🧹 | queue_manage 재시작 때 포트 풀이 초기화됨 [추정] | queue_manage | - | - | 사라짐 | ⛔ | B10에서 `PortManager` 삭제 |
| B5 🗑️ | 🧹 | 큐 서버, 큐 Redis 포트가 호스트에 열림 (비밀번호 없는 Redis 노출) | queue_manage | - | - | 사라짐 | ⛔ | B10에서 삭제. 외부 서버에 띄워 둔 상태라면 `-p`만 먼저 빼기 (P0) |
| B6 🗑️ | 🧹 | `bash -c` 문자열 조립 (명령어 인젝션 구조) | queue_manage | - | - | 사라짐 | ⛔ | 지금은 이름 정규식이 막고 있어요. B10에서 삭제 |
| B7 🗑️ | 🧹 | `docker.sock` 마운트 (뚫리면 호스트 전체) | 인프라 | - | - | 사라짐 | ⛔ | B10에서 필요 없어져요 |
| B8 🗑️ | 🧹 | 생성 순서가 그림과 반대, 중간 실패 시 보상 없음 (포트 누수, 유령 라우트) | queue_manage | - | - | 사라짐 | ⛔ | 컨테이너 기동이 없어지면 단계 자체가 줄어요 |
| B9 🗑️ | 🧹 | 큐 이름에 `auth-service` 같은 예약어 허용 → Eureka 트래픽 탈취 [추정] | queue_manage | - | - | 사라짐 | ⛔ | 큐 이름이 Eureka 서비스 이름이 되는 구조(C1에서 제거) 때문에 생긴 문제 |
| B16 🗑️ | 🧹 | 이미 닫힌 큐를 또 닫을 수 있음 | queue_manage | - | - | 대체 | ⛔ | 상태 머신(B2)이 막아요 |

## C. 큐 서버 (queue)

| ID | 분류 | 항목 | 모듈 | 선행 | 규모 | 멀티 큐 후 | 제안 | 이유 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| C1 ✅ | 🔧 | **멀티 큐 전환**: Redis 키 `queue` 고정 → `queue:{queueId}:*`, `spring.application.name=${SERVICE_NAME}` 제거, 무상태 | queue | - | M | - | **P1** | 이게 안 되면 예약, 라우팅, k8s 전부 못 가요. 이 표에서 가장 많은 항목을 막고 있어요 |
| C2 ✅ | 🧹 | 대기열에 없는 사용자의 순번 조회가 본문 없는 200 [추정] → `QUEUE_001` 에러로 (§6) | queue | - | S | 남음 | **P0** | 한 줄. SDK가 빈 본문을 파싱하다 죽어요 |
| C3 ✅ | 🔧 | 진입을 Lua 하나로: 상태 확인 + 동시 대기자 상한 + ZADD | queue | C1 | M | 남음 | **P1** | 큐당 상한이 없으면 Redis 메모리가 찰 때까지 받아요 |
| C4 ✅ | 🔧 | 순서 점수를 서버 시계 대신 Redis 기준으로 (`TIME` 또는 `INCR`) | queue | C1 | S | 남음 | **P1** | 서버가 여러 대가 되는 순간 필요 (C3에 포함) |
| C5 ✅ | 🧩 | 소비할 때 입장 완료 상태 기록 (`queue:{id}:admitted`, TTL) | queue | C1 | S | 남음 | **P1** | "내 차례가 됐다"와 "잘못된 ID"를 구분할 수 없는 문제의 근본 해결 |
| C6 ✅ | 🧹 | `consume`의 `size` 상한 없음 | queue | - | S | 남음 | P1 | C1 작업 중에 같이 |
| C7 ✅ | 🧹 | 미사용 record (`AddQueueRequest`, `FindRankRequest` 등) | queue | - | S | 남음 | P1 | C1 작업 중에 같이 |
| C8 ✅ | 🔧 | 순번 응답을 숫자에서 객체로 `{status, rank, pollAfterSeconds}` (호환 없이 교체, 결정 로그. `estimatedWaitSeconds`는 C10에서) | queue | C5 | M | 남음 | P2 | SDK 2차(F10)와 같이 |
| C9 ✅ | 🧩 | 적응형 폴링 간격 (`pollAfterSeconds`: 2초/5초/10초) | queue | C8 | S | 남음 | P2 | 결정 로그에 있는 기능. 순번 조회 부하를 줄여요 |
| C10 | 🧩 | 예상 대기 시간 | queue | C8, E5 | S | 남음 | P2 | Streams 통계(E5)가 먼저 있어야 해요 |
| C11 | 🧩 | 패키지별 초당 입장 상한 (소비 Lua에 토큰 버킷, 15/30/60명) | queue | C1, D1 | M | 남음 | P2 | 예약 패키지가 있어야 의미가 있어요 |
| C12 | 🔧 | Kafka가 죽으면 모든 진입이 2초씩 느려짐 (서킷 브레이커 등) | queue | - | M | 남음 | P3 | 지금 정책(타임아웃 후 무시)으로도 동작은 해요 |
| C13 | 🧩 | 사용자 식별자를 받아 중복 진입 방지 | queue, SDK | C1 | M | 남음 | P3 | 지금은 고객 쪽 몫. API 계약이 바뀌어서 결정이 필요해요 |
| C14 | 🧩 | 이탈 처리 (대기 중 떠난 사용자 정리, TTL 또는 하트비트) | queue | C1 | M | 남음 | P3 | 있으면 좋지만 다른 기능이 의존하지 않아요 |
| C15 | 🧩 | FQS가 초당 N명씩 자동 입장시키는 모드 | queue, queue_manage | D1 | L | 남음 | P2 | 2026-12-08 P3 → P2. 패키지의 "초당 입장 수"를 FQS가 직접 지키는 방식 |
| C16 ✅ | 🧩 | Redis 유실 시 Kafka 이벤트 재생으로 대기열 복구 (표식 키 감지, 잠금, meta는 마지막에) | queue_manage | E1, E2 | M | - | P2 | 2026-12-08 결정 8. [redis-recovery.md](ideation/redis-recovery.md) |
| C17 | 🔧 | Redis AOF(`appendfsync everysec`) 보조로 켜기 (compose, 이후 k8s) | 인프라 | - | S | - | P2 | 프로세스 재시작 같은 흔한 경우는 재생 없이 바로 살아나요 |

## D. 예약 (공유 티어)

| ID | 분류 | 항목 | 모듈 | 선행 | 규모 | 멀티 큐 후 | 제안 | 이유 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| D1 ✅ | 🧩 | 예약 도메인: 15분 버킷 용량 카운터, 조건부 증가(마지막 슬롯 동시성), 패키지 S/M/L = 1/2/4 단위 | queue_manage | B2, A3 | L | - | P2 | 공유 티어의 핵심. 지금 코드에 예약, 슬롯이 하나도 없어요 |
| D2 ✅ | 🧩 | 예약 스케줄러: 시작 시 `ACTIVE`, 입장 마감 시 `CLOSING`, 종료 시 `ENDED` + 키 정리 + `END_QUEUE` | queue_manage | D1, B1 | M | - | P2 | 지금은 `@Scheduled`가 0건이라 만료도 안 돼요 |
| D3 ✅ | 🧩 | 예약 정책: 15분 단위, 30분~24시간, 고객당 30%, 시작 7일 이내 취소 불가, 입장 마감 10%(5~30분) | queue_manage | D1 | M | - | P2 | 결정 로그에 확정된 값 그대로 |
| D4 | 🧩 | 예약 화면 (캘린더 + 타임라인, 남은 슬롯 색 표시, 독립 인스턴스 CTA) | 프론트 (없음) | D1 | L | - | P3 | 프론트엔드가 아직 레포에 없어요. API만 먼저 |

## E. 이벤트, event_store

| ID | 분류 | 항목 | 모듈 | 선행 | 규모 | 멀티 큐 후 | 제안 | 이유 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| E1 ✅ | 🔧 | 토픽 `event` → `fqs.queue-events`, 키 `"event"` 고정 → `{tenantId}:{queueId}`, 보존 3일 | common, queue, queue_manage | A3, C1 | M | 남음 | P2 | 지금은 모든 이벤트가 한 파티션으로 몰려요 |
| E2 ✅ | 🔧 | 이벤트 스키마에 `tenantId`, `queueId`, 이벤트 ID, `Instant` 시각 | common | A3 | S | 남음 | P2 | E1과 같이. 진입 이벤트에 `seq`도 추가 (Redis 복구용) |
| E3 ✅ | 🔧 | `common/kafka`와 `common/reactive_kafka` 통합, `BusinessException` 등 복붙 제거 | common | - | M | 남음 | P2 | `BusinessException`이 두 종류라 예외 핸들러가 못 잡을 수 있는 잠재 버그. `common:kafka` 하나(자동 구성)로 합치고 발행·아웃박스 지표와 Prometheus 알림 규칙을 붙임 |
| E4 | 🧩 | event_store 재작성: 아카이브 컨슈머 (`{tenant}/{queue}/{date}.jsonl`, `END_QUEUE`에 마감 + gzip, `ArchiveStorage`) | event_store | E1, B1 | L | - | P2 | 결정된 방향과 지금 코드가 정반대 |
| E5 | 🧩 | Kafka Streams 통계: 큐별 분당 진입 수, 예상 대기 시간 → Redis | event_store | E1 | M | - | P2 | 대기 화면의 예상 대기 시간(C10) 재료 |
| E6 | 🧩 | 리포트 다운로드 API (요약 CSV + jsonl.gz, tenant 검증, 1년 보관) | event_store | E4 | M | - | P2 | 고객에게 보이는 기능 |
| E7 ✅ | 🔧 | Kafka 발행 실패 건수 메트릭 | queue | - | S | 남음 | P2 | 통계 오차를 알 수 있게 |
| E8 ✅ | 🧹 | docker-compose Kafka가 `cp-kafka:latest` + ZooKeeper → 버전 고정 + KRaft | 인프라 | - | S | 남음 | **P1** | C1 개발 중 로컬 환경이 예고 없이 깨질 수 있어요 |
| E9 ✅ | 🧹 | queue_manage의 블로킹 `KafkaService`가 발행 결과를 안 봄 | queue_manage | - | S | 대체 | P2 | E3 통합 때 같이 |
| E10 | 🧹 | `/store` 리플레이에 큐 소유권 검사 없음 (로그인한 누구나 남의 대기자 목록 조회) | event_store | - | - | 사라짐 | ⛔ | E4에서 리플레이 API 삭제. 그 전에 외부 공개할 거면 P0 |
| E11 | 🧹 | 리플레이가 안 끝나거나 빈 결과 [추정], 모든 토픽 구독, 블로킹 호출 | event_store | - | - | 사라짐 | ⛔ | E4에서 삭제 |
| E12 | 🧹 | Streams `foreach` fan-out에서 재발행 유실 가능, 큐별 토픽 무한 증가 | event_store | - | - | 사라짐 | ⛔ | E4에서 삭제 |
| E13 | 🧹 | event_store 죽은 코드 (`schema.sql`, `QueueRepository`, `QueueSnapShot`, 미사용 Redis 등) | event_store | - | - | 사라짐 | ⛔ | E4에서 삭제 |

## F. SDK (`FQS-sdk` 레포)

| ID | 분류 | 항목 | 선행 | 규모 | 멀티 큐 후 | 제안 | 이유 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| F1 ✅ | 🧹 | 서버 주소가 `localhost:19091`로 고정. `serverUrl` 설정 추가 | - | S | 남음 | **P1** | 로컬 밖에서는 SDK를 쓸 수 없어요 |
| F2 ✅ | 🧹 | 초기화 때 validate 응답을 안 읽음 (키가 틀려도 기동 성공) | - | S | 남음 | P1 | F1과 같이 |
| F3 ✅ | 🧹 | HTTP 상태 코드를 안 봄 (401/403에서 파싱 예외) | - | S | 남음 | P1 | F1과 같이 |
| F4 ✅ | 🧹 | 타임아웃, 재시도 없음 (FQS가 느려지면 고객 서비스 스레드가 묶임) | - | S | 남음 | P1 | 대기열 SDK에서 가장 위험한 부분 |
| F5 ✅ | 🔧 | SDK 테스트 없음 | - | M | 남음 | P1 | F1~F4를 고치기 전에 안전망 |
| F6 | 🔧 | FQS가 내려가 있으면 고객 앱이 기동 실패 | - | S | 남음 | P2 | 지연 연결이나 경고로 바꾸기 |
| F7 | 🧹 | `dequeue(null)`이 Javadoc과 달리 NPE | - | S | 남음 | P2 | 사소 |
| F8 | 🔧 | `java-sdk` 싱글턴이라 JVM 하나에 큐 하나만 | - | M | 남음 | P2 | 멀티 큐 구조와 어울리게 |
| F9 | 🔧 | 상태 코드 기반 예외 계층 (`FQSAuthException`, `FQSQueueClosedException`, `FQSRateLimitedException`) | A10 | M | 남음 | P2 | 예약제에서 거절 사유가 늘어나요 |
| F10 | 🧩 | 순번 상태 객체 + `awaitAdmission` 폴링 헬퍼 | C8, C9 | M | 남음 | P2 | 고객 코드가 훨씬 단순해져요 |
| F11 | 🔧 | `java-sdk`를 코어로, `spring-sdk`가 감싸게 (복붙 제거) | - | M | 남음 | P2 | |
| F12 ✅ | 🧹 | 버전 뒤섞임, 배포 경로와 서비스 레포 서브모듈이 원래 레포(`kimgunwooo`)를 가리킴 | - | S | 남음 | P2 | 좌표 `com.github.J0minsu.FQS-sdk:{java-sdk,spring-sdk}:{태그}`, 버전은 태그를 따라가요 |
| F13 | 🔧 | 식별자를 큐 이름에서 `queueId`로 | C1 | S | 남음 | P2 | B 결정(부록)에 따라 |

## G. 문서, 관측, 기타

| ID | 분류 | 항목 | 모듈 | 선행 | 규모 | 멀티 큐 후 | 제안 | 이유 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| G1 ✅ | 🧹 | 설계 문서, 분석 문서, 이 목록을 레포에 커밋 | docs | - | S | - | **P0** | PR 3에 포함 |
| G2 ✅ | 🧹 | README의 API 예시가 옛 계약 (헤더, 경로, 응답 모양 전부 다름) (§0-1) | docs | - | S | 바뀜 | P1 | 지금은 "예시가 낡았음" 경고만 달고, B11 끝난 뒤 새 구조로 다시 쓰기 |
| G3 ✅ | 🧹 | `README-kr.md` 링크가 없는 브랜치를 가리킴, 그림 경로 깨짐 | docs | - | S | 남음 | P1 | G2와 같이 |
| G4 ✅ | 🧹 | payment yml에 카카오 dev 어드민 키 커밋 | payment | - | S | 남음 | **P0** | A1과 같은 종류의 노출. 키 폐기 + 환경변수 |
| G5 | 🔧 | payment를 빌드에서 뺄지 (다른 기능과 연결 없음, 게이트웨이 라우트도 없음) | payment | - | S | 남음 | P3 | 요금 모델이 정해질 때까지 보류 |
| G6 | 🔧 | Prometheus가 큐 서버 메트릭을 수집 못함 (고정 포트 목록) | 인프라 | H1 | S | 대체 | P2 | k8s에서 Pod 자동 수집으로. 부하 테스트 compose 에서는 `dns_sd_configs` 로 해결 (`loadtest/prometheus/prometheus.yml`) |
| G7 | 🧹 | dev compose와 `DockerCommands`에 외부 네트워크 이름 하드코딩 | 인프라 | - | - | 사라짐 | ⛔ | B10, H1에서 정리 |
| G8 | 🧩 | 부하 테스트와 결과 (README의 "대규모 트래픽" 주장의 근거). 계획: [loadtest/plan.md](./loadtest/plan.md) | 전체 | C3 | M | - | P2 | 포트폴리오에서 가장 설득력 있는 자료가 돼요 |
| G9 | 🧹 | 모듈 `build.gradle` 의 jib 설정이 빌드하는 셸의 환경변수(`JWT_SECRET_KEY`, `MYSQL_PASSWORD` 등)를 이미지에 그대로 구워요. 값이 없으면 빌드가 실패하고, 있으면 시크릿이 이미지 레이어에 남아요 | 전체 | - | S | 남음 | P1 | jib `environment` 블록을 지우고 실행 시 주입만. 부하 테스트 빌드는 빈 값으로 우회 중 |
| G10 | 🔧 | k6 `experimental-prometheus-rw` 출력이 v3 에서 빠질 예정 (2.4.0 에서 경고) | loadtest | - | S | - | P3 | k6 v3 로 올릴 때 OpenTelemetry 출력 + Prometheus OTLP 수신으로 |
| G11 | 🔧 | 서비스가 실제로 기동하는지 보는 테스트가 CI 에 없어요. 큐 서버(Redis 템플릿 빈 2개)와 queue_manage(`@Scheduled` 의 "10s")가 기동 실패하는 걸 부하 테스트 환경을 띄우다 발견했어요 | 전체 | - | M | - | P2 | CI 에서 loadtest compose 를 띄워 S0 스모크를 돌리는 잡 |
| G12 | 🧹 | gateway, queue 이미지의 JVM 이 힙을 컨테이너 메모리의 80%(`MaxRAMPercentage`)로 잡아서, 메모리 상한 1GB 에서 부하가 걸리면 OOM 으로 죽어요 (힙 + 메타스페이스 256MB + Netty 다이렉트 버퍼 + ZGC). 부하 테스트 seed 중 게이트웨이가 실제로 죽었어요. k8s 에서 limit 1Gi 면 같은 일이 생겨요 | gateway, queue | - | S | 남음 | P1 | jib `jvmFlags` 를 `-XX:MaxRAMPercentage=50` 정도로, `MaxDirectMemorySize` 명시. 부하 테스트 compose 는 `-Xmx512m` 으로 우회 중 |
| G13 | 🔧 | Redis 가 다시 뜨면(주소가 바뀌면) 큐 서버가 재연결하지 못하고 명령 타임아웃이 계속돼요 (gateway, queue_manage 는 정상). 부하 테스트 초기화 중 발견 | queue | - | S | 남음 | P2 | Lettuce 재연결/DNS 설정 확인. Redis 장애 복구(redis-recovery.md)의 전제라 S7 전에 원인 파악 |
| G14 | 🔧 | 로컬 재측정(2026-12-14, [결과](loadtest/results/2026-12-14-local.md))에서 첫 병목이 게이트웨이로 확인됐어요. 게이트웨이 경유는 큐 서버 1대든 2대든 진입 3,500, 순번 조회 2,000 req/s 에서 멈추고 게이트웨이 CPU 는 2코어 상한에 붙어요. 직접 호출하면 순번 조회가 1대 8,000, 2대 14,000+ 라서 요청당 게이트웨이 CPU 가 큐 서버의 약 4배예요. 큐 데이터 요청마다 `secret:{sha256}` 을 Redis 에서 읽고 SHA-256 을 계산해요 | gateway | G8 | M | 남음 | P1 | 순번 조회 목표 17,600 req/s 의 걸림돌이에요. 게이트웨이 프로파일링 → secret 조회 로컬 캐시(짧은 TTL), 게이트웨이 수평 확장 |
| G15 | 🔧 | 진입 부하 중 Kafka 컨테이너가 CPU 1코어 상한에 붙고, 진입 p95 가 18–42 ms 로 p50(0.6 ms)보다 꼬리가 길어요 (2026-12-14 로컬). 발행은 `publishBestEffort` 라 기다리지 않는데도 영향이 있는지 확인이 필요해요 | queue, loadtest | - | S | 남음 | P2 | Kafka CPU 상한을 올려 S1 을 다시 재고 p95 가 줄어드는지 봐요. 줄면 프로듀서 배치(linger.ms, batch.size) 조정 검토 |

## H. 인프라, k8s, 클라우드

| ID | 분류 | 항목 | 선행 | 규모 | 제안 | 이유 |
| --- | --- | --- | --- | --- | --- | --- |
| H1 | 🧩 | kind 클러스터 + 서비스별 매니페스트 (Helm 또는 Kustomize) | B10 | L | P2 | 컨테이너 기동 코드가 사라진 뒤라야 구성이 단순해요 |
| H2 | 🧩 | Strimzi Kafka (KRaft, 브로커 1, 4.x 고정), Redis, MySQL | H1 | M | P2 | |
| H3 | 🧩 | Vault + External Secrets Operator (로컬) | H1, A1 | M | P2 | 앱은 계속 환경변수로만 읽어요 |
| H4 | 🔧 | Eureka 제거 여부 (k8s Service DNS로 대체) | H1 | M | P2 | 빼면 A2도 구조적으로 사라져요 |
| H5 | 🔧 | 내부 서비스는 ClusterIP, 게이트웨이만 Ingress | H1 | S | P2 | |
| H6 | 🔧 | CI에 통합 테스트 잡 (`-PincludeIntegration`) | H1 | M | P2 | |
| H7 | 🧩 | `QueueProvisioner` + `KubernetesQueueProvisioner`(fabric8): 고객 1명 = Namespace 1개 | C1, B2, H1 | L | P2 | 독립 인스턴스 티어의 본체 |
| H8 | 🧩 | 전용 티어 생성 API 비동기화 (`PROVISIONING` → 상태 폴링) | H7 | M | P2 | |
| H9 | 🧩 | Terraform으로 EKS 검증 후 destroy (Secrets Manager + ESO, S3 아카이브, Strimzi 브로커 3) | H7, E4 | L | P3 | 돈이 드는 유일한 단계라 맨 마지막에 한 번에 |
| H10 | 🧩 | Karpenter, NetworkPolicy, `EcsQueueProvisioner` 대안 | H9 | L | P3 | 선택 확장 |

## 이미 끝난 것

| 항목 | 어디서 |
| --- | --- |
| SDK와 게이트웨이 헤더 이름 통일 (`X-Secret-Key`) | PR 2 |
| 게이트웨이 secretKey 소유권 검사, 내부 헤더 위조 방지, JWT 키 전달 제거 | PR 2 |
| 소비를 `ZPOPMIN`으로 원자화 | PR 2 |
| Kafka 이벤트가 실제로 발행되게 | PR 2 |
| CI (PR마다 `./gradlew check`), `CLAUDE.md`, 설계 문서, 단언 없는 테스트 정리 (G1) | PR #3 |
| JWT 키·카카오 키 환경변수화 (A1, G4), 디스커버리 로케이터 차단 (A2), END_QUEUE 이벤트 (B1), 순번 조회 빈 응답 (C2) | PR #4 |
| closeQueue 권한 검사 (A5), `@Valid` (A6), 이메일 unique·role 문자열 (A7, A8), Kafka 4.3.1 KRaft (E8) | PR #5 |
| JWT `tenantId` 클레임, `X-Tenant-Id` (A3) | PR #6 |
| 멀티 큐 전환 (C1, C3~C7), 상태 머신 (B2), Redis 메타 등록 (B10, B12), secret 해시 + 게이트웨이 단일 라우트 (A4, B11, A12), 응답 오타 (B14). B3~B9, B16 은 코드째 삭제 🗑️ | PR #7 |
| README 새로 쓰기 (G2, G3), 문서 상태 갱신 | PR #8 |
| SDK: `serverUrl`, 시작 시 키 확인, 상태 코드, 타임아웃, 테스트 (F1~F5) | FQS-sdk PR #1 |
| SDK 배포 경로를 `J0minsu/FQS-sdk` 로, 서브모듈 URL (F12) | FQS-sdk PR #5, `.gitmodules` |

---

## 우선순위 요약

| 등급 | 항목 | 개수 |
| --- | --- | --- |
| **P0** | A1, A2, B1, C2, G1, G4 | 6 |
| **P1** | A3~A8, A12, B2, B10, B11, B12, C1, C3~C7, E8, F1~F5, G2, G3 | 25 |
| **P2** | A9~A11, A14, B13, B14, C8~C11, C15~C17, D1~D3, E1~E7, E9, F6~F13, G6, G8, H1~H8 | 40 |
| **P3** | A16, A17, B15, C12~C14, D4, G5, H9, H10 | 10 |
| **⛔** | A13, A15, B3~B9, B16, E10~E13, G7 | 15 |

### 제안한 흐름

1. **P0 묶음** (하루 이내): 키 두 개 교체(A1, G4), 한 줄 버그 둘(B1, C2), 로케이터 끄기(A2). 전부 멀티 큐 후에도 남는 코드예요.
2. **P1 앞쪽**: 작은 정리(A5~A8, F1~F5, E8, G2)는 C1과 독립이라 언제 해도 돼요.
3. **P1 본체**: C1 → (C3~C7) → A3, A4, B2 → B10, B11. 여기까지 끝나면 ⛔ 대부분이 코드째 사라져요.
4. **P2**: D(예약)와 E(이벤트)는 서로 독립, H(k8s)는 B10 이후 병렬 가능.

### 정한 것 (2026-12-08)

1. 우선순위는 제안대로 확정. 단 **C15 자동 입장 모드는 P2**로 올렸어요 (이번 묶음에는 미포함).
2. 지금 코드는 **로컬 전용**으로 보고, ⛔ 항목은 그대로 ⛔ (PR #7에서 코드째 사라졌어요).
3. 큐 식별자는 **URL에서 `queueId`**, 큐 이름은 표시용으로만 써요.
