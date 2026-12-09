# CLAUDE.md

FQS(Flexible Queue Service)는 티켓팅 같은 대규모 트래픽용 **대기열 B2B SaaS**예요. 고객 서비스는 SDK(별도 레포 `J0minsu/FQS-sdk`)로 붙어요. 지금은 포트폴리오 목적이지만 "실제로 돌아가게"가 기준이에요.

이 파일은 이 레포에서 작업하는 에이전트와 사람이 **매번 먼저 읽는 규칙**이에요. 짧게 유지하고, 자세한 건 링크로 넘겨요.

## 먼저 읽을 문서

| 문서 | 언제 |
| --- | --- |
| [docs/roadmap.md](docs/roadmap.md) | 지금 어느 단계인지, 다음에 뭘 할지 |
| [docs/ideation/architecture.md](docs/ideation/architecture.md) | 설계 방향과 **결정 로그** (확정된 건 결정 로그뿐) |
| [docs/ideation/provisioning.md](docs/ideation/provisioning.md) | 독립 인스턴스(Kubernetes, fabric8) 설계 |
| [docs/ideation/redis-recovery.md](docs/ideation/redis-recovery.md) | Redis 유실 시 Kafka 재생 복구와 트레이드오프 |

## 빌드와 테스트

- JDK 17 (Gradle toolchain이 17을 요구해요), Gradle 8.10 래퍼
- 멀티모듈이라 명령은 항상 루트에서 `./gradlew`로 실행해요

```bash
./gradlew check                          # 전체 컴파일 + 테스트 (CI와 같은 명령)
./gradlew :service:queue:test            # 모듈 하나만
./gradlew :service:queue:test --tests '*RedisServiceConsumeTest'   # 테스트 클래스 하나만
./gradlew test -PincludeIntegration      # @Tag("integration") 테스트까지 포함
```

- `./gradlew build`는 쓰지 않아요. 상위 컨테이너 프로젝트(`:common`, `:service` 등)의 `bootJar`가 메인 클래스를 못 찾아 실패해요. 이미지는 jib으로 따로 만들어요 (`Makefile`의 `image-and-push`).
- **Redis 테스트**는 `localhost:6379`에 Redis가 없으면 `assumeTrue`로 건너뛰어요. 로컬에서 끝까지 돌리려면 `docker run -d -p 6379:6379 redis:7.4-alpine`. CI는 Redis 서비스 컨테이너를 붙여서 항상 돌려요.
- **Kafka 테스트**는 `spring-kafka-test`의 EmbeddedKafka를 써서 외부 브로커가 필요 없어요.
- CI: `.github/workflows/ci.yml`. PR과 main 푸시마다 `./gradlew check --continue`.

## 모듈 지도

| 모듈 | 역할 | 스택 | 포트 |
| --- | --- | --- | --- |
| `service:eureka` | 서비스 디스커버리 | Eureka Server | 19090 |
| `service:gateway:gateway_server` | 진입점. JWT(관리 API) / `X-Secret-Key`(큐 데이터 API, `secret:{sha256}` 조회) 인증, 라우팅 (큐 데이터는 정적 라우트 하나 + 전용 티어 필터) | Spring Cloud Gateway (WebFlux), Redis | 19091 |
| `service:auth` | 가입, 로그인, JWT 발급 | Spring MVC, Security | 19092 |
| `service:user` | 루트/IAM 사용자 | Spring MVC, JPA | 19093 |
| `service:queue_manage` | 큐 생성/닫기/조회, secretKey 발급(해시만 저장), Redis에 큐 메타 등록 | Spring MVC, JPA, Redis | 19095 |
| `service:queue` | 무상태 큐 서버. 모든 큐를 `queue:{queueId}:*` 키로 처리. 줄 서기, 순번 조회, 입장(consume) (Lua 스크립트) | WebFlux, Reactive Redis | 19096 |
| `service:event_store` | Kafka 이벤트 소비, 저장, 재발행 | WebFlux, Reactive MongoDB, Kafka Streams | 19098 |
| `service:payment` | 결제 (docker-compose에 포함되지 않음) | Spring MVC, JPA | 19097 |
| `common:domain` | 공통 응답, 예외, 유틸, 큐 Redis 키 규칙(`QueueRedisKeys`), `QueueStatus`, `QueueTier` | 라이브러리 | - |
| `common:kafka` | 큐 이벤트 계약 (`QueueEvent`, `EventType`, `KafkaTopics`)과 발행기. `QueueEventPublisher`(CompletableFuture) 하나에 `ReactiveQueueEventPublisher`(Mono 어댑터). 의존만 하면 자동 구성으로 빈이 생겨요 | 라이브러리, spring-kafka | - |

서비스 내부 패키지는 `presentation`(controller, request) → `application`(service, response) → `domain` → `infrastructure`(config, repository, 외부 연동) 순서로 의존해요.

## 핵심 결정 요약

전체 근거는 architecture.md의 결정 로그에 있어요. 여기와 다르면 **결정 로그가 맞아요.**

- **하이브리드 2티어:** 공유 클러스터(예약제) + 고객 전용 독립 인스턴스. 고객은 같은 API와 SDK를 써요.
- **공유 티어:** 큐마다 컨테이너를 띄우지 않아요. 무상태 큐 서버 N대 + 공유 Redis의 `queue:{queueId}:*` 키.
- **독립 인스턴스:** 고객 1명 = k8s Namespace 1개. `QueueProvisioner` 인터페이스 뒤에 `KubernetesQueueProvisioner`(fabric8). 개발은 로컬 kind, 클라우드는 Terraform으로 EKS를 잠깐 띄우고 destroy.
- **Redis가 대기열의 진실(source of truth)이에요.** Kafka는 기록, 아카이브, 통계, 그리고 **Redis 유실 시 복구(이벤트 재생)** 용이고 요청 처리의 핵심 경로가 아니에요. Kafka 발행이 실패해도 큐 요청은 성공시키고 로그만 남겨요.
- **Kafka:** 모든 티어가 공유하는 클러스터 하나, 토픽은 용도별 소수(`fqs.queue-events`, 키 `{tenantId}:{queueId}`, 진입 이벤트에 `seq`), KRaft, 4.x 버전 고정, 보존 3일.
- **시크릿:** 로컬 Vault, EKS는 Secrets Manager, 둘 다 External Secrets Operator로 k8s Secret에 동기화. 앱은 환경변수로만 읽어요.
- **예약 정책:** 1 단위 = 초당 입장 15명 + 동시 대기자 7,500명. S/M/L = 1/2/4 단위. 15분 단위, 30분~24시간. 고객당 30% 한도. 시작 7일 이내 취소 불가.

## 작업 규칙

- **설계를 바꾸는 결정은 코드보다 결정 로그에 먼저 적어요.** 로드맵 순서가 바뀌면 roadmap.md의 변경 기록에도 한 줄.
- **시크릿을 커밋하지 않아요.** 키, 비밀번호, 토큰은 yml에 `${ENV_VAR}` 자리만 두고 값은 환경변수로. `.env`는 커밋 금지.
- **셸 명령 문자열을 조립하지 않아요.** 외부 입력이 들어가는 `bash -c`/`Runtime.exec`는 금지.
- **리액티브 코드에서 `block()`을 쓰지 않아요.** `Mono`/`Flux`를 만들었으면 반환하거나 체인에 연결해요. 버려진 `Mono`는 실행되지 않아요 (실제로 Kafka 이벤트가 하나도 안 나가던 버그의 원인).
- **Redis에서 "읽고 지우기"는 원자적으로** (`ZPOPMIN`, Lua 스크립트, 트랜잭션). 따로 두 번 호출하면 동시 요청에서 중복이 생겨요.
- **테스트:** 새 로직에는 단언이 있는 테스트를 같이 넣어요. 외부 인프라(Eureka, DB, 실제 Kafka)가 필요한 테스트는 `@Tag("integration")`을 붙여 기본 실행에서 빼요. 단언 없는 실험용 테스트는 커밋하지 않아요.
- **완료 전에 `./gradlew check`를 통과시켜요.** 실패를 숨기려고 테스트를 지우거나 `@Disabled` 하지 않아요.
- **커밋 메시지:** `type(scope): 한국어 요약`. type은 `feat`, `fix`, `refactor`, `test`, `docs`, `ci`, `chore`. scope는 모듈 이름 (예: `fix(queue): dequeue 를 ZPOPMIN 으로 원자화`).
- **PR:** `.github/PULL_REQUEST_TEMPLATE.md` 양식을 따르고, 한 PR에는 한 가지 목적만.

## 알려진 함정

- 큐 Redis 키를 새로 만들 때는 `QueueRedisKeys`를 거쳐요. `{queueId}` 중괄호는 Redis Cluster 해시 태그라서 한 Lua 스크립트가 같은 큐의 여러 키를 다룰 수 있어요.
- Lua 스크립트(`service/queue/src/main/resources/scripts/`)를 고치면 `RedisServiceTest`를 로컬 Redis로 꼭 돌려 봐요. Redis가 없으면 조용히 건너뛰어서 통과한 것처럼 보여요.
- 이벤트는 `QueueEventPublisher`/`ReactiveQueueEventPublisher`로만 보내요. `KafkaTemplate`을 직접 쓰면 발행 지표(`fqs.events.publish`)와 프로듀서 설정(acks=all, 타입 헤더 없음)이 빠져요. 요청을 실패시키면 안 되는 곳은 `publishBestEffort`, 성공을 확인해야 하는 곳(아웃박스)은 `publish`.
- 큐 이벤트는 `QueueEvent`의 팩토리(`addQueue` 등)로 만들어요. 진입 이벤트에는 Redis가 준 `seq`를 꼭 넣어요. 없으면 Kafka 재생 복구에서 순서가 깨져요.
- 입장(CONSUME) 이벤트는 서비스에서 직접 발행하지 않아요. `consume.lua`가 `queue:{id}:outbox`에 남기고 `AdmissionOutboxRelay`가 보내요. 직접 발행을 다시 붙이면 두 번 나가요.
- 대기열 상태를 바꾸는 새 동작(이탈 등)을 만들면 이벤트도 발행하고 `QueueStateRebuilder`에 반영해요. 안 그러면 Redis 복구 때 그 변화가 사라져요.
- DB 구조가 바뀌면 `docs/migrations/`에 SQL을 남겨요. `hbm2ddl.auto=update`는 컬럼을 지우지 않아요.
