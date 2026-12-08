# FQS 기능별 코드 레벨 분석

- 기준: `FQS-flexible-queue-service` main `12ad7a1` (PR 2 머지 직후), `FQS-sdk` master `10ebcbe`
- 작성일: 2026-12-08
- 방법: 코드를 직접 읽어서 추적했어요. 서비스를 띄워서 재현한 건 아니라서, 실행해 봐야 확정되는 항목은 **[추정]** 으로 표시했어요.
- 목표 아키텍처는 [architecture.md](../ideation/architecture.md), [provisioning.md](../ideation/provisioning.md) 기준이에요.

상태 표기: ✅ 동작 / 🟡 부분 구현 / 🔴 스텁 또는 미구현

---

## 0. 한눈에 보기

### 기능별 상태

| # | 기능 | 상태 | 한 줄 요약 |
| --- | --- | --- | --- |
| 1 | 회원가입, 로그인 (ROOT) | ✅ | 동작해요. 다만 user-service 에러가 전부 "가입 중 문제 발생"으로 뭉개져요 |
| 2 | IAM 계정 | 🟡 | 만들고 로그인까지만 돼요. IAM 권한으로 할 수 있는 API가 하나도 없어요 |
| 3 | 큐 생성, 프로비저닝 | 🟡 | 해피 패스는 돼요. 실패 처리, 만료, 설정값 4종은 저장만 하고 안 써요 |
| 4 | 큐 종료 | 🟡 | 컨테이너는 내리지만 종료 이벤트가 `START_QUEUE`로 나가요 (버그) |
| 5 | 진입 (enqueue) | ✅ | Redis ZADD + Kafka 발행. 상한, 중복 방지, 이탈 처리는 없어요 |
| 6 | 순번 조회 (rank) | 🟡 | 대기 중이면 돼요. 대기열에 없는 사용자는 빈 200 응답이 나가요 [추정] |
| 7 | 소비 (dequeue) | ✅ | ZPOPMIN으로 원자적. "입장 허용" 상태는 어디에도 안 남아요 |
| 8 | 게이트웨이 라우팅, 인증 | ✅ | secretKey와 JWT 분기는 탄탄해요. 디스커버리 로케이터 우회로가 열려 있어요 [추정] |
| 9 | 이벤트 발행 | ✅ | PR 2 이후 실제로 Kafka에 나가요 |
| 10 | event_store (분배, 리플레이) | 🔴 | 토픽 재분배는 돌지만 리플레이 API는 데모 수준이에요. 저장소가 없어요 |
| 11 | SDK | 🟡 | 3개 메서드는 돼요. 서버 주소 하드코딩, 검증 결과 무시, 에러 처리 구멍이 있어요 |
| 12 | 결제 (payment) | 🔴 | 카카오페이 데모 코드. 게이트웨이 라우트도 없고 다른 기능과 연결이 없어요 |

### 지금 런타임 구조

```mermaid
flowchart LR
    SDK[고객 서버 + SDK] -->|X-Secret-Key| GW[gateway :19091]
    ADMIN[관리자] -->|Bearer JWT| GW
    GW -->|/auth/**| AUTH[auth :19092]
    AUTH -->|Feign| USER[user :19093]
    USER --> MYSQL[(MySQL fqs)]
    GW -->|/api/queue/**| QM[queue_manage :19095]
    QM --> MYSQL
    QM -->|docker run| QS[큐 서버 컨테이너<br/>큐마다 1개]
    QM -->|docker run| QR[(큐 전용 Redis<br/>큐마다 1개)]
    GW -->|/큐이름/queue/**<br/>Eureka lb| QS
    QS --> QR
    QM --> PR[(플랫폼 Redis<br/>secretKey, route, 포트 풀)]
    GW --> PR
    QS -->|event 토픽| K[(Kafka)]
    QM -->|event 토픽| K
    K --> ES[event_store :19098]
    ES -->|큐이름 토픽으로 재발행| K
    GW -->|/store/**| ES
```

### 저장소별 데이터 지도

**플랫폼 Redis** (gateway, queue_manage가 공유. 키에 접두사가 거의 없어요)

| 키 | 타입 | 쓰는 곳 | 읽는 곳 | 내용 |
| --- | --- | --- | --- | --- |
| `{secretKey}` (16자 원문 그대로) | Set | queue_manage `saveQueueInfoToRedis` | gateway `RedisQueueSecretKeyValidator`, queue_manage `/validate` | member = 큐 이름 |
| `route:{queueId}` | String(JSON `ApiRoute`) | queue_manage `addApiRoute` | gateway `RouteServiceImpl.getAll` (`KEYS route:*`) | `{routeIdentifier, uri: lb://큐이름, method, path: /큐이름/queue/**}` |
| `available_spring_ports` | Set | queue_manage `PortManager` | 같음 | 8080~8090 |
| `available_redis_ports` | Set | queue_manage `PortManager` | 같음 | 6380~6390 |

**큐 전용 Redis** (큐마다 컨테이너 1개)

| 키 | 타입 | 내용 |
| --- | --- | --- |
| `queue` (고정 상수 `CommonConstraints.QUEUE_NAME`) | Sorted Set | member = 서버가 만든 UUID, score = 진입 시각(초 단위 실수) |

**MySQL**

| 테이블 | 서비스 | 주요 컬럼 |
| --- | --- | --- |
| `p_group` | user | id, group_name, group_leader_name, email, password(BCrypt), role |
| `p_single` | user | id, group_id(FK), name, email, password, role |
| `queues` | queue_manage | queue_id, user_id, name(unique), secret_key(unique, 평문), is_active, expiration_time, spring_port, redis_port, 설정값 4종 |

**Kafka**

| 토픽 | 발행 | 구독 | 키 | 값 |
| --- | --- | --- | --- | --- |
| `event` | 큐 서버(진입, 소비), queue_manage(시작) | event_store Kafka Streams | 문자열 `"event"` 고정 | `QueueCommand{serviceName, userId, eventType, createdAt}` |
| `{큐 이름}` | event_store가 재발행 | event_store 리플레이 | 큐 이름 | 같음 |

키가 `"event"`로 고정이라 모든 큐의 이벤트가 한 파티션으로 몰려요. 순서는 지켜지지만 파티션을 늘려도 분산이 안 돼요.

---

## 0-1. README, 발표 자료가 말하는 것과 실제 코드

**자료 확인 결과**: 발표 장표 파일(pdf, pptx)은 레포에 없어요. `README.md`와 `docs/README-kr.md`에 Canva 링크(`canva.com/design/DAGU1Sn5DZs/...`)만 있고, 이 분석 환경에서는 Canva 접속이 막혀 있어 내용을 열어 보지 못했어요. 그래서 README 두 개와, 장표에서 가져온 것으로 보이는 그림 3장(`docs/images/service-range.png`, `range-detail.png`, `dynamic-instance-creation.png`)을 기준으로 비교했어요. 장표를 PDF로 내보내 주면 이 절을 보강할 수 있어요.

### 소개 문구 대 구현

| README, 그림이 말하는 것 | 실제 코드 | 판정 |
| --- | --- | --- |
| "대기열별로 별도의 인스턴스를 생성해 독립 환경 제공" | 큐마다 큐 서버 + Redis 컨테이너를 띄워요. 다만 같은 호스트 1대, 자원 제한 없음, 최대 11개 | 🟡 격리는 프로세스 수준까지만 |
| "루트 권한과 하위 권한 계정으로 세부 관리" | IAM 계정은 만들고 로그인만 돼요. 하위 권한으로 할 수 있는 API가 없어요 (2번) | 🔴 기획만 |
| "라이브러리 형태로 편리하게 제공" | SDK 2종이 있고 계약도 맞아요. 서버 주소가 localhost로 고정 (11번) | 🟡 |
| "대규모 트래픽을 처리" | 큐 서버는 논블로킹이지만 큐당 1대 고정이라 수평 확장이 안 돼요. 부하 테스트 코드나 결과도 레포에 없어요 | 🔴 근거 없음 |
| 큐 생성 옵션: 메시지 보존 기간, 최대 크기, 만료 시간, 순서 보장, 중복 허용 | 5개 모두 DB에 저장만 하고 동작에 반영되지 않아요 (3번) | 🔴 기획만 |
| 그림: secretKey로 "줄 서기, 내 순번, 다음 손님" 3가지 요청 | `add`, `ranks`, `consume` 3개 API와 정확히 대응해요 | ✅ |
| 그림: Gateway, QueueManage, MySQL, Redis(라우팅), 큐별 Queue+Redis, Kafka, EventStore | 구성 요소는 그림 그대로 있어요 | ✅ |

### 그림과 코드가 어긋나는 세부

- **`range-detail.png`의 큐 내용**: 그림에는 같은 UUID가 다른 시각으로 **두 번씩** 들어 있어요(`9fe822a2...`, `72c17282...`, `8f042daa...`). "중복 허용" 옵션을 표현한 것으로 보여요. 실제 코드는 Redis Sorted Set이라 같은 member가 두 번 들어갈 수 없고, 애초에 식별자를 서버가 매번 새 UUID로 만들기 때문에 "같은 사용자가 다시 줄 서기"라는 개념 자체가 없어요. `messageDuplicationAllowed`는 구현된 적이 없는 옵션이에요.
- **`dynamic-instance-creation.png`의 순서**: 그림은 ① 생성 요청 → ② DooD로 인스턴스 생성 → ③ MySQL 저장 → ④ 라우팅 정보 저장 → ⑤⑥ 게이트웨이 refresh 순서예요. 코드(`QueueService.createQueue`)는 **MySQL 저장 → secretKey와 라우팅 저장 → refresh → 컨테이너 기동** 순서라 반대예요. 그래서 컨테이너가 뜨기도 전에(또는 기동에 실패해도) 라우트와 secretKey가 먼저 살아 있게 돼요.
- **DooD(Docker outside of Docker)**: 그림의 표현대로 queue_manage 컨테이너가 호스트의 `docker.sock`을 마운트해서 형제 컨테이너를 띄워요. 구현은 Docker API가 아니라 `bash -c "docker run ..."` 셸 호출이에요.

### README의 사용법이 지금 코드와 다른 곳

| README | 실제 (main) |
| --- | --- |
| 헤더 `secretKey` | `X-Secret-Key` |
| 진입 `POST /{queueName}/api/queue` | `POST /{queueName}/queue/add` |
| 소비 `POST /{queueName}/api/queue/consume` | `POST /{queueName}/queue/consume` |
| 순번 `GET /{queueName}/api/queue/ranks` | `GET /{queueName}/queue/ranks` |
| 진입 응답 `data: { userId: ... }` | `data: "uuid 문자열"` |
| 소비 응답 `data: { consumes: [...] }` | `data: [...]` |
| 순번 응답 `data: { rank: 7 }` | `data: 7` (0부터 시작) |
| 검증 응답 예시가 `userId` | `data: true/false` |
| 한국어 README 링크가 `feat/readme` 브랜치 | 그 브랜치는 없어요(main만 있어요). `README-kr.md` 안의 그림 경로도 하나가 깨져 있어요 |

README대로 호출하면 진입, 소비, 순번이 전부 실패해요. SDK는 실제 경로를 쓰고 있어서 SDK 사용자는 영향이 없지만, README는 다시 써야 해요.

---

## 1. 회원가입, 로그인 (ROOT)

**상태: ✅ 동작 / 에러 전달과 데이터 무결성은 🟡**

### 흐름

```mermaid
sequenceDiagram
    participant C as 클라이언트
    participant GW as gateway
    participant A as auth
    participant U as user
    participant DB as MySQL
    C->>GW: POST /auth/signup
    Note over GW: 화이트리스트라 인증 없이 통과
    GW->>A: lb://auth-service
    A->>A: @Valid (NotBlank, 이메일 정규식)
    A->>U: Feign POST /user/signup
    U->>DB: existsByEmail 후 save (BCrypt)
    U-->>A: RootUserDto
    A-->>C: success true, data RootUserDto
    C->>GW: POST /auth/login/root
    GW->>A: 통과
    A->>U: Feign POST /user/login/root
    U->>DB: findByEmail, BCrypt matches
    A->>A: JwtUtil.createAccessToken (HS512, 1시간)
    A-->>C: Authorization 헤더에 Bearer 토큰
```

### 코드 위치

| 단계 | 파일, 메서드 |
| --- | --- |
| 게이트웨이 화이트리스트 | `gateway/config/SecurityConfig.WHITE_LIST` |
| 진입점 | `auth/controller/AuthController.signup`, `loginRoot` |
| 서비스 간 호출 | `auth/client/UserServiceClient` (OpenFeign, `user-service`) |
| 가입, 로그인 로직 | `user/service/UserService.signup`, `login(LogInRequestDto)` |
| 토큰 발급 | `auth/jwt/JwtUtil.createAccessToken` |

- JWT 클레임: `id`(ROOT의 PK), `email`, `role`(`ROLE_ROOT`), `iss`, `iat`, `exp`. 서명은 HS512.
- 토큰은 응답 **헤더** `Authorization: Bearer ...`로만 내려가요. 리프레시 토큰, 로그아웃, 토큰 폐기는 없어요.

### 에러 처리

- user-service에는 `@RestControllerAdvice`가 **없어요.** `EMAIL_ALREADY_EXISTS` 같은 `BusinessException`이 그대로 500이 되고, auth의 `AuthService`가 `catch (Exception)`으로 전부 잡아서 `AUTH_001 회원가입 중 문제가 발생했습니다`(400) 하나로 바꿔요. 클라이언트는 이메일 중복인지 서버 장애인지 구분할 수 없어요.
- 로그인도 같아요. 이메일 없음, 비밀번호 틀림, user-service 다운이 모두 `AUTH_002`예요. (계정 존재 여부를 숨기는 효과는 있지만 의도한 설계는 아니에요.)

### 눈에 띄는 점

- `p_group.email`에 **unique 제약이 없어요.** `existsByEmail` 확인 후 `save`라서 동시에 두 번 가입하면 중복 계정이 생길 수 있어요.
- `role` 필드에 `@Enumerated`가 없어서 DB에 숫자(ordinal)로 저장돼요. enum 순서를 바꾸면 기존 데이터의 의미가 바뀌어요.
- JWT 서명 키가 `auth`, `gateway`의 `application.yml`, `application-dev.yml` 네 곳에 평문으로 커밋돼 있어요 (기존에 알려진 이슈).
- user-service 포트(19093)가 dev compose에서 호스트로 열려 있고 자체 인증이 없어요. 포트에 직접 닿으면 `/user/createIAM` 등을 인증 없이 부를 수 있어요.

### 목표 아키텍처로 가려면

- ROOT 계정이 곧 **테넌트(고객)** 가 돼요. `tenantId`를 JWT 클레임과 `X-Tenant-Id` 헤더로 흘려보내야 예약, 전용 Namespace, Kafka 키(`{tenantId}:{queueId}`)가 모두 같은 식별자를 쓸 수 있어요.
- JWT 키는 yml에서 빼고 k8s Secret(Vault 또는 Secrets Manager + ESO)으로 주입해요.
- user-service에 예외 핸들러를 추가하고, auth는 Feign `ErrorDecoder`로 원인 코드를 그대로 전달하게 바꿔요.
- k8s로 가면 내부 서비스는 ClusterIP만 두고 gateway만 Ingress로 노출해요. 포트 직접 접근 문제가 구조적으로 사라져요.

---

## 2. IAM 계정

**상태: 🟡 생성, 로그인, 목록만 있고 권한 모델이 비어 있어요**

### 흐름

```mermaid
sequenceDiagram
    participant R as ROOT 사용자
    participant GW as gateway
    participant A as auth
    participant U as user
    R->>GW: POST /auth/createIAM (Bearer)
    GW->>GW: JWT 검증, X-User-Id와 X-User-Roles 부착
    GW->>A: 전달
    A->>A: JwtAuthenticationFilter로 한 번 더 검증
    A->>A: @PreAuthorize ROLE_ROOT
    A->>A: request.groupId = JWT의 userId
    A->>U: Feign POST /user/createIAM
    U->>U: IAM 이메일 중복 확인, BCrypt, 저장
    U-->>R: IAMUserDto (ResponseBody 래핑 없음)
```

| API | 진입점 | 비고 |
| --- | --- | --- |
| `POST /auth/createIAM` | `AuthController.creatIAMAccount` | ROOT만. `@Valid`가 빠져 있어서 DTO의 `@NotBlank`, `@Pattern`이 **동작하지 않아요** |
| `POST /auth/login/iam` | `AuthController.loginIam` | JWT의 `id`는 IAM의 PK, role은 `ROLE_IAM` |
| `GET /auth/showMembers` | `AuthController.getMembers` | ROOT만. 자기 그룹의 IAM 목록 |

### 눈에 띄는 점

- **IAM 토큰으로 할 수 있는 일이 없어요.** queue_manage의 모든 API가 `@AuthorizationRequired({"ROLE_ROOT"})`이고, 큐 소유권도 `queue.userId == X-User-Id`(ROOT PK)로만 봐요. IAM의 `X-User-Id`는 IAM PK라서 그룹의 큐와 연결할 방법이 없어요.
- IAM 로그인 요청의 `groupName`은 auth에서 `@NotBlank`로 필수인데, user-service DTO에는 그 필드가 없어서 **버려져요.** 이메일만으로 찾아요. IAM 이메일은 전체에서 유일해야 해요.
- `IAMUserDto.groupName`은 채워지지 않아 항상 null이에요.
- `UserService.createAccount`의 `userRepository.findById(groupId).get()`은 없는 그룹이면 `NoSuchElementException`(500)이에요.
- `createIAM`, `showMembers` 응답만 `SuccessResponseBody`로 감싸지 않아서 다른 API와 응답 모양이 달라요.
- ROOT와 IAM이 다른 테이블이라 PK가 겹쳐요. JWT의 `id`만 보면 ROOT 1번과 IAM 1번을 구분할 수 없고, `role`을 같이 봐야 해요.

### 목표 아키텍처로 가려면

- JWT에 `tenantId`(= ROOT PK)를 넣으면 IAM도 "어느 고객 소속인지" 바로 알 수 있어요. 그다음 IAM 권한 범위(예: 큐 조회와 리포트 다운로드는 허용, 예약과 삭제는 ROOT만)를 정하면 돼요.
- 권한 범위를 당장 정하지 않을 거라면 IAM은 로드맵에서 뒤로 미뤄도 다른 기능에 영향이 없어요.

---

## 3. 큐 생성, 프로비저닝

**상태: 🟡 해피 패스만 동작. 목표 아키텍처에서 가장 많이 바뀌는 부분이에요**

### 흐름

```mermaid
sequenceDiagram
    participant R as ROOT
    participant GW as gateway
    participant QM as queue_manage
    participant DB as MySQL
    participant PR as 플랫폼 Redis
    participant D as Docker (호스트 소켓)
    participant K as Kafka
    R->>GW: POST /api/queue (Bearer)
    GW->>QM: X-User-Id, X-User-Roles 부착
    QM->>QM: AuthorizationAspect ROLE_ROOT 확인
    QM->>QM: @Valid 이름 정규식 6~16자
    QM->>DB: existsByName
    QM->>PR: SPOP available_spring_ports, available_redis_ports
    QM->>QM: secretKey 생성 (SecureRandom 16바이트, base64url 16자)
    QM->>DB: INSERT queues
    QM->>PR: SADD secretKey 큐이름
    QM->>PR: SET route:id ApiRoute JSON
    QM->>GW: GET /routes/refresh-routes
    QM->>D: bash -c docker run 큐이름_redis
    QM->>D: bash -c docker run 큐이름_queue_server
    QM->>K: event 토픽에 START_QUEUE (비동기, 결과 안 봄)
    QM-->>R: queueId, secreteKey
```

### 코드 위치

| 단계 | 파일, 메서드 |
| --- | --- |
| 진입점 | `queue_manage/presentation/controller/QueueController.createQueue` |
| 권한 | `infrastructure/aop/AuthorizationAspect` (`@AuthorizationRequired` + 마지막 인자가 `HttpServletRequest`일 때만 적용) |
| 오케스트레이션 | `application/service/QueueService.createQueue` (`@Transactional`) |
| 포트 풀 | `application/service/PortManager` |
| 컨테이너 기동 | `infrastructure/docker/DockerService.runServices`, `DockerCommands` |
| 라우트 등록 | `QueueService.addApiRoute`, `refreshRoutes` |
| 이벤트 | `application/service/KafkaService.startQueueCommand` (`common/kafka`, 블로킹 KafkaTemplate) |

요청, 응답:

```
POST /api/queue
{ "name": "2024-mama-thai", "messageRetentionPeriod": 9999, "maxMessageSize": 9999,
  "expirationTime": "2026-12-31T12:00:00", "messageOrderGuaranteed": false, "messageDuplicationAllowed": false }

200 { "success": "true", "data": { "queueId": 1, "secreteKey": "Z0-piGC3ZP0ghe9x" } }
```

응답 필드명이 `secreteKey`(오타)예요. secretKey는 이때 한 번만 내려주고 조회 API(`GET /api/queue`)에서는 빼는 정책은 좋아요. 다만 DB에는 평문으로 저장돼요.

### 큐 서버 컨테이너가 뜨는 방식

- 이미지 `kwforu/queue`에 `SERVICE_NAME=큐이름`, `REDIS_HOST=큐이름_redis`를 넣어 실행해요.
- 큐 서버는 `spring.application.name=${SERVICE_NAME}`으로 **큐 이름 그대로 Eureka에 등록**돼요. 게이트웨이는 `lb://큐이름`으로 찾아가요.
- `-p {springPort}:8080`으로 호스트 포트를 열지만, dev 프로필의 큐 서버는 `server.port: 19096`으로 떠요. 그래서 이 포트 매핑은 **아무 데도 연결되지 않아요** [추정]. 실제 통신은 도커 네트워크 안에서 Eureka가 알려준 주소로 가요. 반면 `-p {redisPort}:6379`는 비밀번호 없는 Redis를 호스트에 실제로 노출해요.

### 에러 처리와 구멍

| 상황 | 지금 동작 |
| --- | --- |
| 이름 중복 | 409 `QUEUE_001` |
| 포트 소진 (12번째 큐) | 410 `QUEUE_004` |
| `docker run` 실패 | `DockerService.executeCommand`가 예외와 종료 코드를 **로그만 남기고 삼켜요.** 사용자는 200과 secretKey를 받지만 큐는 없어요 |
| 컨테이너가 떴지만 아직 준비 안 됨 | 확인 로직 없음 (코드에 TODO로 남아 있어요). 생성 직후 진입 요청은 실패할 수 있어요 |
| 중간 실패 시 보상 | 없어요. 포트는 SPOP으로 이미 빠져서 누수되고, Redis의 secretKey와 route는 DB 롤백과 무관하게 남아요 |
| queue_manage 재시작 | `PortManager.@PostConstruct`가 22개 포트를 **전부 다시 풀에 넣어요.** 사용 중인 포트가 다시 할당될 수 있어요 [추정] |
| 게이트웨이 라우트 갱신 실패 | 로그만 남기고 계속 진행 |

### 저장만 하고 쓰지 않는 것

- `expirationTime`: 스케줄러가 없어요(`@Scheduled` 검색 결과 0건). 만료 시각이 지나도 큐는 계속 살아 있어요. `PATCH /api/queue/{id}/expiration-time`도 DB 값만 바꿔요.
- `messageRetentionPeriod`, `maxMessageSize`, `messageOrderGuaranteed`, `messageDuplicationAllowed`: 큐 서버로 전달되지 않아요. 단위도 정해지지 않았어요(엔티티에 TODO).

### 보안 메모

- **명령어 인젝션**: `DockerService`가 큐 이름을 `bash -c` 문자열에 넣는 구조는 그대로예요. 다만 현재 유일한 호출 경로인 `createQueue`는 `@Valid`로 `^[a-zA-Z0-9-]{6,16}$`만 통과시키기 때문에 지금 당장 셸 메타문자를 넣을 방법은 없어 보여요. 위험한 건 "검증이 컨트롤러 한 곳에만 있다"는 점이에요. 다른 호출 경로가 생기거나 정규식이 느슨해지면 바로 뚫려요.
- **예약어 미차단**: 큐 이름이 Eureka 서비스 이름이 되는데 `auth-service`, `user-service`, `event-store` 같은 이름이 정규식을 통과해요. 이런 이름으로 큐를 만들면 같은 이름의 Eureka 인스턴스가 하나 더 생겨서 `lb://auth-service` 트래픽 일부가 큐 서버로 갈 수 있어요 [추정].
- 이름이 `-`로 시작하면 도커 컨테이너 이름 규칙에 걸려서 `docker run`이 실패하고, 위의 "삼키기" 때문에 조용히 죽은 큐가 돼요.
- queue_manage 컨테이너에 `/var/run/docker.sock`이 마운트돼 있어요. queue_manage가 뚫리면 호스트 전체가 넘어가요.

### 목표 아키텍처로 가려면

생성이 **두 갈래**로 나뉘어요.

| 항목 | 지금 | 공유 티어 | 전용 티어 |
| --- | --- | --- | --- |
| "큐 생성"의 실체 | 컨테이너 2개 기동 | **예약 승인 + Redis에 메타 등록** (즉시) | 고객 Namespace가 이미 있으면 메타 등록, 없으면 프로비저닝 |
| 기동 코드 | `DockerService` + `bash -c` | 없음 | `QueueProvisioner` → `KubernetesQueueProvisioner`(fabric8) |
| API 모양 | 동기 200 | 동기 | **비동기** (요청 → `PENDING` → 상태 폴링) |
| 용량 제한 | 포트 11개 | 처리량 슬롯 + 15분 버킷 카운터 | ResourceQuota |
| 라우팅 정보 | `route:{id}` → `lb://큐이름` | 라우팅 테이블 `queueId → shared` | `queueId → dedicated, endpoint` |

없애는 것: `PortManager`, `DockerService`, `DockerCommands`, `springPort`/`redisPort` 컬럼, 게이트웨이 `route:*` 동적 라우트, `resources/docker-compose.yml`.

새로 필요한 것:

- **예약 도메인**: `Reservation`(tenantId, queueId, 패키지 S/M/L, 시작, 종료, 입장 마감), 15분 버킷 용량 카운터와 조건부 증가, 고객당 30% 한도, 7일 이내 취소 불가.
- **활성화 스케줄러**: 예약 시작 시 큐를 `ACTIVE`로, 입장 마감 시 `CLOSING`으로, 종료 시 `ENDED`로 바꾸고 정리해요. 지금 비어 있는 "만료 처리"가 이걸로 채워져요.
- **큐 상태 머신**: `is_active` boolean 대신 `RESERVED → ACTIVE → CLOSING → ENDED` (전용 티어는 앞에 `PROVISIONING`, `FAILED`).
- **tier, tenantId, package 컬럼**과 큐별 상한값(초당 입장, 동시 대기자). 지금의 설정값 4종은 실제 의미가 있는 값으로 교체하거나 지워요.
- secretKey는 해시로 저장하고, Redis 매핑도 `secret:{hash} → queueId`처럼 접두사를 붙여요.

---

## 4. 큐 종료

**상태: 🟡**

진입점은 `PATCH /api/queue/{queueId}/close` → `QueueService.closeQueue`예요. 순서는 소유권 확인 → `isActive=false`, `expirationTime=now` → `docker stop/rm` 4개 → 포트 반납 → `route:{id}` 삭제 → secretKey 키 삭제 → 라우트 갱신 → Kafka 발행이에요.

- **버그**: 마지막에 `kafkaService.startQueueCommand(...)`를 불러요(`QueueService.java:141`). `endQueueCommand`는 정의만 있고 아무도 호출하지 않아요. 그래서 `END_QUEUE` 이벤트는 한 번도 발행되지 않고, 리플레이 결과는 항상 `Running`이에요. 목표 구조에서 "큐 종료 이벤트가 오면 파일을 마감하고 압축"하는 아카이브의 트리거가 바로 이 이벤트라서 꼭 고쳐야 해요.
- **권한 체크 누락**: `closeQueue` 컨트롤러 메서드에만 `HttpServletRequest` 인자가 없어요. `AuthorizationAspect`의 포인트컷이 `args(.., httpRequest)`라서 이 메서드에는 **ROLE_ROOT 검사가 적용되지 않아요.** 소유권 검사(`userId` 일치)가 있어서 실제 피해는 없지만, 애노테이션이 붙어 있는데 동작하지 않는 상태예요.
- 이미 닫힌 큐를 또 닫을 수 있어요(`isActive` 확인 없음). 그사이 다른 큐가 받아 간 포트를 다시 풀에 넣게 돼요.
- 닫힌 큐의 이름은 unique 제약 때문에 재사용할 수 없고, Kafka의 큐 이름 토픽은 남아요.
- 큐에 남아 있던 대기자는 Redis 컨테이너와 함께 사라져요. 안내 없이 끊겨요.

### 목표 아키텍처로 가려면

- 공유 티어: 종료는 스케줄러가 예약 종료 시각에 실행해요. 입장 마감(`CLOSING`) 단계에서 신규 진입만 막고, 종료 시 `queue:{id}:*` 키 정리 + `END_QUEUE` 발행 + 남은 대기자에게 "운영 종료" 응답을 줘요.
- 전용 티어: 큐 종료는 키 정리, 고객 환경 해지는 `deprovision`(Namespace 삭제)으로 분리돼요.

---

## 5. 진입 (enqueue)

**상태: ✅ 핵심 경로 동작**

### 흐름

```mermaid
sequenceDiagram
    participant S as 고객 서버 (SDK)
    participant GW as gateway
    participant PR as 플랫폼 Redis
    participant Q as 큐 서버
    participant QR as 큐 전용 Redis
    participant K as Kafka
    S->>GW: POST /큐이름/queue/add, X-Secret-Key
    GW->>GW: 내부 헤더 제거, 경로 정규식 매칭
    GW->>PR: SISMEMBER secretKey 큐이름
    GW->>Q: X-Secret-Key 제거 후 lb://큐이름
    Q->>Q: 경로의 이름 == spring.application.name 확인
    Q->>Q: UUID.randomUUID
    Q->>QR: ZADD queue score=현재시각 member=UUID
    Q->>K: event 토픽에 ADD_QUEUE (ack까지 대기, 최대 2초)
    Q-->>S: success true, data UUID
```

### 코드 위치

| 단계 | 파일, 메서드 |
| --- | --- |
| 진입점 | `queue/presentation/controller/QueueController.createUserIdAndAddOnQueue` |
| 서비스 | `queue/application/service/QueueService.createUserIdAndAddOnQueue` |
| Redis | `queue/redis/service/RedisService.lineUp` |
| 이벤트 | `common/reactive_kafka/.../EventSourcingExecutor.createEvent` |

- 큐 서버는 WebFlux + Reactive Redis + reactor-kafka로 전 구간이 논블로킹이에요.
- score는 `LocalDateTime.now()`를 UTC로 간주한 epoch 초 + 나노초 소수부예요. double 정밀도 한계로 대략 마이크로초 아래는 구분이 안 되고, 그 안에서 겹치면 UUID 사전순이 돼요.
- Kafka 발행은 응답 전에 끝나기를 기다려요. 실패하거나 2초(`fqs.event.publish-timeout`)를 넘기면 로그만 남기고 성공으로 응답해요. "Redis가 기준, 이벤트는 기록용"이라는 원칙이 코드에 반영돼 있어요. 다만 **Kafka가 죽어 있으면 모든 진입 요청이 2초씩 느려져요.**

### 에러 처리

| 상황 | 응답 |
| --- | --- |
| 헤더 없음 | 게이트웨이 401 (본문 없음) |
| 키가 이 큐 것이 아님, Redis 장애 | 게이트웨이 403 (fail-closed, 본문 없음) |
| 경로의 큐 이름과 서버 이름 불일치 | 400 `COMMON_0003` |
| 큐 전용 Redis 장애 | 500 `COMMON_002` |

### 지금 없는 것

- **사용자 식별자를 받지 않아요.** 서버가 UUID를 만들어 주기 때문에 같은 사람이 여러 번 호출하면 여러 자리를 차지해요. 중복 진입 방지는 고객 쪽 몫이에요.
- **상한이 없어요.** 동시 대기자 수 제한, 요청 속도 제한이 없어서 Redis 메모리가 찰 때까지 받아요.
- **이탈 처리가 없어요.** 대기 중 브라우저를 닫은 사용자도 소비될 때까지 자리를 차지해요. TTL이나 하트비트가 없어요.
- `AddQueueRequest`, `FindRankRequest`, `AddQueueResponse` 등 record는 정의만 있고 쓰이지 않아요.

### 목표 아키텍처로 가려면

- 큐 서버가 **무상태 + 멀티 큐**가 돼야 해요. 지금은 "서버 1대 = 큐 1개"라서 Redis 키가 `queue` 고정이고, 서버 이름과 경로를 비교해요. 이걸 요청의 `queueId`로 키를 만드는 방식으로 바꿔요. 예: `queue:{queueId}:waiting`(ZSET), `queue:{queueId}:meta`(HASH: 상태, 상한, 입장 마감 시각). (키 이름은 제안이에요. 문서에는 `queue:{queueId}:*`까지만 정해져 있어요.)
- 서버 여러 대가 같은 ZSET에 쓰게 되니 score를 **서버 시계가 아니라 Redis 기준**으로 잡아야 해요. Lua 스크립트 안에서 `TIME` 또는 `INCR queue:{id}:seq`를 쓰면 순서가 서버 간 시계 차이에 흔들리지 않아요.
- 진입 한 번에 "상태 확인(ACTIVE인지, 입장 마감 전인지) + 동시 대기자 상한 확인(`ZCARD`) + ZADD"를 **Lua 스크립트 하나로** 원자적으로 처리해요. 패키지 상한(S: 7,500명 등)이 여기서 강제돼요.
- 큐 서버의 Eureka 등록과 `spring.application.name=${SERVICE_NAME}` 방식은 없어져요. k8s Service가 대신해요.
- 이벤트 토픽은 `fqs.queue-events`, 키는 `{tenantId}:{queueId}`로 바꿔요. `QueueCommand`에 `tenantId`, `queueId`가 들어가야 해요.

---

## 6. 순번 조회 (rank, 폴링)

**상태: 🟡 대기 중인 사용자는 정상. 그 외 케이스가 비어 있어요**

### 흐름

```mermaid
sequenceDiagram
    participant S as 고객 서버 (SDK)
    participant GW as gateway
    participant Q as 큐 서버
    participant QR as 큐 전용 Redis
    S->>GW: GET /큐이름/queue/ranks?identifier=UUID
    GW->>GW: secretKey 검증 (진입과 동일)
    GW->>Q: 전달
    Q->>QR: ZRANK queue UUID
    Q-->>S: success true, data 7
```

- 진입점: `QueueController.getRank` → `QueueService.getCurrentOrder` → `RedisService.getMyRank`
- 반환값은 `ZRANK` 그대로라 **0부터 시작**해요. 맨 앞 사람이 0이에요. README 예시의 `{"rank": 7}` 모양과 달리 실제 응답은 `"data": 7`이에요.
- 이벤트는 발행하지 않아요(조회라서 맞는 선택이에요).

### 구멍

- **대기열에 없는 identifier**(이미 소비됨, 오타, 다른 큐의 ID): 리액티브 `ZRANK`는 결과가 nil이면 에러가 아니라 **빈 Mono**를 돌려줘요. `onErrorMap(NOT_EXIST_WAITING_INFO)`는 에러일 때만 타기 때문에 실행되지 않고, 컨트롤러가 빈 Mono를 반환해서 **본문 없는 200**이 나가요 [추정]. `QUEUE_001 대기열에 존재하지 않는 사용자입니다`는 사실상 죽은 코드예요. SDK는 빈 본문을 파싱하다 예외가 나요. `switchIfEmpty(Mono.error(...))`로 고치면 돼요.
- 그래서 대기자 입장에서는 **"내 차례가 됐다"와 "잘못된 ID다"를 구분할 수 없어요.** 소비된 사용자의 상태가 어디에도 남지 않기 때문이에요 (7번 참고).
- 폴링 간격 안내가 없어요. 클라이언트가 마음대로 폴링해요.
- 예상 대기 시간이 없어요.

### 목표 아키텍처로 가려면

- 응답을 숫자 하나에서 객체로 바꿔요. 예: `{ status: WAITING | ADMITTED | NOT_FOUND | CLOSED, rank, pollAfterSeconds, estimatedWaitSeconds }`.
- **적응형 폴링**: rank에 따라 `pollAfterSeconds`를 2초 / 5초 / 10초로 내려줘요(1,000번째, 10,000번째 경계). SDK와 대기 화면이 이 값을 따르게 해요.
- **예상 대기 시간**: Kafka Streams가 계산한 "최근 분당 입장 수"를 Redis에 써 두고, 순번 조회 때 `대기 인원 ÷ 분당 입장 수`로 계산해요.
- 조회는 가장 호출이 많은 API가 돼요(L 패키지 기준 초당 약 4,300건). secretKey 검증의 Redis 조회를 게이트웨이에서 짧게 캐시하는 것도 같이 고려해요.

---

## 7. 소비 (consume, dequeue)

**상태: ✅ 원자성 확보 (PR 2). 전달 보장과 "입장 상태"는 없어요**

### 흐름

```mermaid
sequenceDiagram
    participant S as 고객 서버 (SDK)
    participant GW as gateway
    participant Q as 큐 서버
    participant QR as 큐 전용 Redis
    participant K as Kafka
    S->>GW: POST /큐이름/queue/consume?size=N, X-Secret-Key
    GW->>Q: secretKey 검증 후 전달
    Q->>Q: size 0 이하면 400 QUEUE_002
    Q->>QR: ZPOPMIN queue N
    loop 꺼낸 사용자마다 (병렬, 응답 순서는 유지)
        Q->>K: event 토픽에 CONSUME_QUEUE
    end
    Q-->>S: success true, data UUID 목록
```

- 진입점: `QueueController.consumeQueue` → `QueueService.consume` → `RedisService.consume`
- `ZPOPMIN`이라 여러 요청, 여러 인스턴스가 동시에 불러도 같은 사용자가 두 번 나오지 않아요. `RedisServiceConsumeTest`가 이걸 검증해요.
- `flatMapSequential`로 발행은 병렬, 응답 순서는 대기열 순서를 유지해요.
- 빈 큐면 `data: []`예요.

### 설계상 알아둘 점

- **누가 소비를 부르나**: 고객 서버가 직접 불러요. FQS가 "초당 N명씩 자동 입장"시키는 기능은 없어요. 입장 속도는 전적으로 고객이 `consume`을 얼마나 자주, 몇 명씩 부르느냐로 정해져요.
- **at-most-once**: Redis에서 꺼낸 뒤 응답이 유실되면(타임아웃, 네트워크) 그 사용자들은 사라져요. ack나 재전달이 없어요.
- **입장 상태가 안 남아요**: 꺼낸 UUID는 응답으로만 전달돼요. 대기자가 순번을 폴링하면 6번의 빈 응답을 받게 돼요. "입장 토큰" 개념이 없어서 고객이 직접 `소비된 UUID → 입장 허용`을 저장하고 대기 화면에 알려줘야 해요.
- `size` 상한이 없어요. 큰 값을 넣으면 한 번에 전부 꺼내고 그만큼 Kafka 발행을 해요.

### 목표 아키텍처로 가려면

- 키를 `queue:{queueId}:waiting`으로 바꾸는 건 진입과 같아요.
- **초당 입장 상한 강제**: 패키지의 "초당 15/30/60명"을 여기서 지켜야 해요. Lua 스크립트로 토큰 버킷을 확인하고 허용된 만큼만 `ZPOPMIN` 해요.
- **입장 상태 기록**: 꺼낸 사용자를 `queue:{id}:admitted`(TTL 있는 SET 또는 ZSET)에 넣어 두면 순번 조회가 `ADMITTED`를 돌려줄 수 있어요. pop과 기록을 같은 Lua 스크립트에서 하면 유실 구간도 없어져요.
- 통계용으로 소비 이벤트가 중요해져요(예상 대기 시간의 분자). 발행 실패를 삼키는 지금 정책은 유지하되, 실패 건수를 메트릭으로 노출해야 통계 오차를 알 수 있어요.
- (선택) FQS가 주도하는 자동 입장 모드. 예약 패키지의 초당 입장 수대로 서버가 알아서 꺼내고, 고객은 웹훅이나 폴링으로 받아요. 문서에는 아직 결정이 없으니 열린 질문으로 올릴 만해요.

---

## 8. 게이트웨이 라우팅, 인증

**상태: ✅ 인증 분기는 PR 2로 정리됨. 라우팅 쪽에 우회로와 레거시가 남아 있어요**

### 인증 흐름

```mermaid
flowchart TD
    REQ[요청] --> STRIP[X-User-Id, X-User-Roles, X-SecretKey 제거]
    STRIP --> WL{화이트리스트?}
    WL -->|예| PASS[그대로 통과]
    WL -->|아니오| QP{/이름/queue/add,consume,ranks ?}
    QP -->|예| SK{X-Secret-Key 있음?}
    SK -->|없음| R401[401]
    SK -->|있음| RV{Redis SISMEMBER<br/>secretKey, 큐이름}
    RV -->|아님 또는 오류| R403[403]
    RV -->|맞음| QS[X-Secret-Key 제거 후 큐 서버로]
    QP -->|아니오| JWT{Bearer JWT 유효?}
    JWT -->|헤더 없음| R403b[403]
    JWT -->|서명, 만료 오류| R401b[401]
    JWT -->|유효| HDR[X-User-Id, X-User-Roles 부착 후 전달]
```

- 구현: `gateway/security/GatewayAuthenticationFilter` (WebFilter, `SecurityConfig`에서 등록), `RedisQueueSecretKeyValidator`
- 화이트리스트: `/auth/signup`, `/auth/login/root`, `/auth/login/iam`, `/routes/refresh-routes`, `/api/queue/validate`, `/actuator/health`
- 하위 서비스는 JWT를 다시 보지 않고 `X-User-*` 헤더를 믿어요(auth만 예외로 자체 검증). 게이트웨이가 외부에서 온 같은 이름의 헤더를 먼저 지우기 때문에 게이트웨이를 통하는 한 안전해요.
- 테스트: `GatewayAuthenticationFilterTest`(9건), `RedisQueueSecretKeyValidatorTest`(3건). 이 레포에서 가장 테스트가 잘 된 부분이에요.

### 라우팅 방식 세 가지가 섞여 있어요

| 방식 | 정의 위치 | 대상 |
| --- | --- | --- |
| 정적 라우트 | `application(-dev).yml`의 `spring.cloud.gateway.routes` | `/auth/**`, `/api/user/**`, `/api/queue/**`, `/store/**`(dev만) |
| Redis 동적 라우트 | `ApiRouteLocatorImpl` + `RouteServiceImpl` (`KEYS route:*`) | `/큐이름/queue/**` → `lb://큐이름` |
| 디스커버리 로케이터 | `spring.cloud.gateway.discovery.locator.enabled: true` | Eureka에 등록된 **모든** 서비스를 `/서비스ID/**`로 자동 노출 |

### 눈에 띄는 점

- **디스커버리 로케이터 우회로** [추정]: 로케이터는 기본 설정에서 `/USER-SERVICE/**`(Eureka의 대문자 서비스 ID) 경로를 자동으로 만들고 접두사를 떼서 전달해요. JWT 필터는 통과해야 하지만 **유효한 토큰만 있으면 누구나** `/USER-SERVICE/user/createIAM`(임의의 `groupId`로 남의 그룹에 IAM 생성)이나 `/USER-SERVICE/user/showMembers?rootId=남의ID`를 부를 수 있어요. auth에 걸어 둔 `@PreAuthorize ROLE_ROOT`와 "groupId는 토큰에서 꺼낸다"는 보호를 건너뛰는 길이에요. 정적 라우트와 Redis 라우트만으로 충분하니 로케이터를 끄는 게 맞아요.
- `/api/user/**` 정적 라우트는 user-service로 가지만 컨트롤러는 `/user/**`라서 **맞는 경로가 없어요.** 죽은 라우트예요.
- `/routes/refresh-routes`가 인증 없이 열려 있어요. 부를 때마다 Redis `KEYS route:*`가 돌아요. 내부 전용으로 돌려야 해요.
- `/api/queue/validate`도 인증 없이 열려 있고 속도 제한이 없어요. secretKey가 96비트라 무차별 대입은 비현실적이지만, 헤더가 없으면 500이 나가요(`MissingRequestHeaderException`이 일반 예외 핸들러로 떨어져요).
- `ApiRouteLocatorImpl`이 `@Service`이면서 `GatewayConfiguration`에서 `@Bean`으로도 만들어져요. 같은 로케이터가 두 번 등록돼요.
- `gateway/application/service/RedisService`, `CacheConfig`(전체 주석), `UserDto`는 쓰이지 않아요. base `application.yml`의 `temporary-queue` 라우트도 레거시예요.
- 게이트웨이 거절 응답은 본문이 없어요. SDK가 원인을 알 수 없어요(11번 참고).

### 목표 아키텍처로 가려면

- 라우팅 기준이 "큐 이름 = Eureka 서비스 이름"에서 **"queueId → 라우팅 테이블(tier, endpoint)"** 로 바뀌어요.
  - 공유 티어: 모든 큐가 같은 Service(`queue-server.fqs-shared`)로 가요. 큐별 라우트가 필요 없어요.
  - 전용 티어: `queueId → fqs-tenant-{tenantId}` Namespace의 Service로 가요.
  - 구현은 Redis 동적 라우트를 큐마다 만드는 대신, 게이트웨이 필터 하나가 라우팅 테이블을 조회해 대상 URI를 바꾸는 방식이 단순해요(Spring Cloud Gateway의 `GATEWAY_REQUEST_URL_ATTR` 변경). 테이블은 Redis 해시 + 게이트웨이 로컬 캐시(짧은 TTL)로 두면 돼요.
- secretKey 검증과 라우팅 조회를 **한 번의 조회**로 합칠 수 있어요. `secret:{hash}` → `{queueId, tenantId, tier, endpoint, status}`.
- 게이트웨이가 `X-Queue-Id`, `X-Tenant-Id`를 붙여서 큐 서버로 넘기면 큐 서버는 경로 파싱 없이 키를 만들 수 있어요.
- **rate limit**이 게이트웨이의 새 책임이 돼요(시끄러운 이웃 방지). Spring Cloud Gateway의 `RequestRateLimiter`(Redis 토큰 버킷)를 큐별 키로 걸 수 있어요.
- Eureka는 k8s로 가면 빼도 돼요. k8s Service DNS가 같은 역할을 해요. 디스커버리 로케이터 문제도 같이 사라져요.

---

## 9. 이벤트 발행 (큐 서버, queue_manage → Kafka)

**상태: ✅ PR 2 이후 실제 발행됨**

| 발행 위치 | 모듈 | 이벤트 | userId | 실패 시 |
| --- | --- | --- | --- | --- |
| 큐 서버 `QueueService` | `common/reactive_kafka` | `ADD_QUEUE`, `CONSUME_QUEUE` | 대기자 UUID | 로그 후 무시 (2초 타임아웃) |
| queue_manage `KafkaService` | `common/kafka` (블로킹) | `START_QUEUE` (생성 때, 그리고 버그로 종료 때도) | null | `CompletableFuture.runAsync`로 던지고 결과를 안 봐요 |

- 메시지: `QueueCommand(serviceName, userId, eventType, createdAt)`. `serviceName`이 곧 큐 이름이에요.
- `EventType`에 `FINISH_WORK`, `END_QUEUE`가 있지만 발행하는 곳이 없어요.
- `common/kafka`와 `common/reactive_kafka`에 같은 이름의 클래스(`EventSourcingExecutor`, `EventProducerService`, `KafkaConfig`)가 따로 있고, `common/domain`과 `common/kafka_common`에도 `BusinessException`, `ParsingUtil`, `KafkaUtil`, `CommonConstraints`가 복붙돼 있어요. `kafka_common`의 `BusinessException`은 `domain` 것과 **다른 클래스**라서, 각 서비스의 `GlobalExceptionHandler`가 어느 쪽을 import했는지에 따라 잡히지 않을 수 있어요.
- 테스트: `EventSourcingExecutorTest`(5건), `EventProducerServiceEmbeddedKafkaTest`(임베디드 KRaft 브로커, 1건), `QueueServiceEventTest`(2건).

### 목표 아키텍처로 가려면

- 토픽 `event` → `fqs.queue-events`, 키 `"event"` 고정 → `{tenantId}:{queueId}`.
- 스키마에 `tenantId`, `queueId`, 이벤트 ID(중복 제거용)를 넣어요. `createdAt`은 `LocalDateTime` 대신 타임존이 있는 `Instant`로 바꿔요(서버 여러 대가 발행하니까요).
- `common/kafka`(블로킹)와 `common/reactive_kafka`를 하나의 계약 모듈로 정리하고, 복붙된 유틸은 `common/domain`으로 합쳐요.
- `END_QUEUE` 발행을 살려요. 아카이브의 트리거예요.

---

## 10. event_store (토픽 분배, 리플레이)

**상태: 🔴 "이벤트 소싱"이라고 부르기엔 저장소와 복원 로직이 없어요**

### 지금 하는 일 두 가지

**(1) 토픽 분배**: `kafka/config/KafkaStreamsConfig.queueCommandKStream`

```mermaid
sequenceDiagram
    participant K1 as Kafka event 토픽
    participant ST as Kafka Streams (event_store)
    participant AD as KafkaAdmin
    participant K2 as Kafka 큐이름 토픽
    K1->>ST: QueueCommand
    ST->>ST: 처음 보는 serviceName?
    ST->>AD: 토픽 생성 (파티션 1, RF 1)
    ST->>K2: 같은 메시지 재발행 (구독만 걸고 결과 안 기다림)
```

- Streams의 `foreach` 안에서 리액티브 발행을 `subscribe()`만 해요. 재발행이 실패해도 Streams의 오프셋은 넘어가서 **유실될 수 있고**, 큐 토픽 안의 순서도 보장되지 않아요.
- 토픽 목록은 기동 시 한 번 읽어 메모리 `HashSet`에 캐시해요. 인스턴스를 2대 이상 띄우는 건 고려돼 있지 않아요.
- 큐 하나에 토픽 하나라서 큐가 늘면 토픽이 계속 늘어요.

**(2) 리플레이 API**: `GET /store?serviceName=&from=&to=` → `kafka/consumer/EventHandler.replay`

- 의도: 큐 토픽을 처음부터 읽어서 `ADD_QUEUE`면 추가, `CONSUME_QUEUE`면 제거해 "그 시점의 대기열"을 복원하고 `{activeStatus, queue: [UUID...]}`를 돌려줘요.
- 실제 코드의 문제 [추정, 실행 확인 필요]:
  - `KafkaReceiver`가 패턴 `.*`로 **모든 토픽**을 구독해요. `event` 토픽과 큐 토픽에 같은 이벤트가 두 번 들어 있고, 다른 큐의 이벤트도 같이 읽어요.
  - `takeWhile`은 조건이 처음 깨지는 순간 스트림을 **끝내요.** 가장 오래된 이벤트가 `from`보다 이전이면 바로 빈 결과로 끝나요. 반대로 모든 이벤트가 조건을 만족하면 다음 이벤트를 기다리며 **응답이 끝나지 않아요.**
  - 오프셋 비교는 "요청한 큐 토픽의 최신 오프셋"과 "지금 읽은 레코드(어느 토픽이든)의 오프셋"을 비교해요. 서로 다른 토픽의 오프셋이라 의미가 없어요.
  - `KafkaReceiver` 빈 하나를 공유해서 리플레이 요청이 동시에 2개 들어오면 뒤 요청이 실패해요.
  - `AdminClient.listOffsets(...).get()`이 리액티브 스레드를 블로킹해요.
- 권한: `/store/**`는 JWT만 있으면 통과해요. `AuthorizationAspect`가 있지만 컨트롤러에 안 붙어 있고, **큐 소유권 검사가 없어요.** 로그인한 누구나 다른 고객 큐의 이벤트(대기자 UUID 목록)를 조회할 수 있어요.

### 죽은 코드

- `schema.sql`의 `event_store` 테이블(큐 설정 컬럼이 들어 있어요. 예전 queue 테이블의 복사본으로 보여요), `QueueRepository`(`java.util.Queue`를 엔티티로 잘못 import), `QueueSnapShot`(빈 클래스), `EventRequest`(자기 자신을 필드 타입으로 사용), `KafkaObjectInitializer`(전체 주석), `EventHandler` 파일 끝의 UUID 메모 주석, `reactiveKafkaTemplate` 빈.
- Redis 의존성과 `RedisConfig`가 있지만 event_store는 Redis를 쓰지 않아요.

### 목표 아키텍처로 가려면

사실상 **다시 만드는 범위**예요. 결정된 방향이 지금 코드와 정반대라서요.

| 항목 | 지금 | 목표 |
| --- | --- | --- |
| 역할 | 토픽 재분배 + 리플레이 | **아카이브 컨슈머** + 통계 |
| 저장 | 없음 (Kafka가 저장소) | `{tenant}/{queue}/{date}.jsonl`에 append, 큐 종료 시 gzip 후 PV/MinIO/S3 |
| Kafka 보존 | 무제한 가정 | 3일 |
| 토픽 | `event` + 큐별 토픽 동적 생성 | `fqs.queue-events` 하나 (전용 고객은 접두사 토픽 + ACL) |
| Kafka Streams | `foreach`로 fan-out | 1분 텀블링 윈도우 집계 (분당 진입 수, 예상 대기 시간) |
| API | 리플레이 (소유권 검사 없음) | 리포트 다운로드 (요약 CSV, 원본 jsonl.gz), tenant 검증 필수 |

- 지울 것: `KafkaStreamsConfig`의 fan-out, 큐별 토픽 생성, `EventHandler.replay`, 위의 죽은 코드 전부.
- 새로 만들 것: 일반 컨슈머(수동 커밋, 파일 flush 후 커밋), 파일 마감 로직(`END_QUEUE` 수신 시), 저장소 추상화(`ArchiveStorage` 인터페이스에 로컬 PV / S3 구현), Streams 토폴로지 2개와 결과를 Redis에 쓰는 싱크, 리포트 API.
- 용어도 정리하면 좋아요. 목표 구조는 Redis가 진실의 원천이고 이벤트는 기록과 통계용이라 "이벤트 소싱"보다는 **"이벤트 로그/아카이브"** 가 정확해요.

---

## 11. SDK (`FQS-sdk`)

**상태: 🟡 3개 메서드는 서버와 계약이 맞아요. 운영에 쓰기엔 구멍이 있어요**

### 구조

- `java-sdk`: 순수 Java 17. `FQSSdkConfig.getInstance(secretKey, queueName)` 싱글턴으로 만들어요.
- `spring-sdk`: Spring Boot 자동 설정. `f4.fqs.secretKey`, `f4.fqs.queueName`만 넣으면 `FQSSdk` 빈이 생겨요.
- 두 모듈의 코드는 패키지 이름과 설정 방식만 다르고 **거의 같은 내용의 복사본**이에요(`FQSSdkImpl` diff는 포맷 차이뿐).
- HTTP는 JDK `HttpClient`, JSON은 Jackson. 의존성을 최소로 둔 건 SDK로서 좋은 선택이에요.

### 흐름

```mermaid
sequenceDiagram
    participant APP as 고객 앱
    participant SDK as FQSSdk
    participant GW as gateway
    Note over SDK: 초기화 (앱 기동 시)
    SDK->>GW: GET /api/queue/validate?queueName=, X-Secret-Key
    GW-->>SDK: data true 또는 false (SDK는 결과를 안 봐요)
    SDK->>SDK: endpointUrl = 서버주소/큐이름/queue
    APP->>SDK: enqueue()
    SDK->>GW: POST endpointUrl/add
    GW-->>SDK: data UUID
    APP->>SDK: retrieveQueueRank(uuid)
    SDK->>GW: GET endpointUrl/ranks?identifier=uuid
    APP->>SDK: dequeue(size)
    SDK->>GW: POST endpointUrl/consume?size=N
```

| SDK 메서드 | HTTP | 서버 진입점 | 반환 |
| --- | --- | --- | --- |
| `enqueue()` | `POST /{queue}/queue/add` | `QueueController.createUserIdAndAddOnQueue` | `String` (UUID) |
| `dequeue(Integer size)` | `POST /{queue}/queue/consume?size=` | `QueueController.consumeQueue` | `List<String>` |
| `retrieveQueueRank(UUID)` | `GET /{queue}/queue/ranks?identifier=` | `QueueController.getRank` | `Long` (0부터) |

헤더 이름(`X-Secret-Key`), 경로, 응답 래퍼(`success` 값으로 성공/실패 타입을 구분) 모두 현재 서버와 일치해요.

### 구멍

- **서버 주소 하드코딩**: `FQSConstants.FQS_SERVER_URL = "http://localhost:19091"`. 설정으로 바꿀 방법이 없어서 로컬 밖에서는 쓸 수 없어요. 최우선으로 고쳐야 해요.
- **검증 결과를 버려요**: 초기화 때 `/api/queue/validate`를 호출하지만 응답 본문을 읽지 않아요(`FQSSdkConfig.java:33`). 키가 틀려도 연결만 되면 정상 기동하고, 첫 API 호출에서야 실패해요.
- **HTTP 상태 코드를 안 봐요**: 게이트웨이의 401, 403은 본문이 없어요. SDK는 빈 문자열을 JSON으로 파싱하려다 NPE 또는 `Failed to extract data` 예외가 나요 [추정]. 고객은 "키가 틀렸다"는 걸 알 수 없어요.
- **타임아웃, 재시도 없음**: `HttpClient.newHttpClient()` 기본값이라 요청 타임아웃이 없어요. FQS가 느려지면 고객 서비스의 스레드가 같이 묶여요. 대기열 SDK에서는 꽤 위험한 부분이에요.
- 초기화에서 연결 실패 시 예외를 던져서 **FQS가 내려가 있으면 고객 앱이 기동하지 못해요.**
- `dequeue(null)`은 Javadoc("null이면 기본값")과 달리 NPE예요.
- `java-sdk`는 싱글턴이라 **JVM 하나에서 큐를 하나만** 쓸 수 있어요. 두 번째 `getInstance`의 인자는 무시돼요.
- 버전이 뒤섞여 있어요: 루트 `build.gradle` 1.0.0, `spring-sdk/build.gradle` 0.0.1, 태그 v0.0.3, 브랜치 release/1.0.1.
- 배포 경로와 문서가 원래 레포(`kimgunwooo/FQS-sdk`) 기준이에요. 서비스 레포의 서브모듈(`.gitmodules`)도 그쪽을 가리켜요. 지금 작업 중인 `J0minsu/FQS-sdk`와 어긋나 있어요.
- 테스트가 없어요.
- 서비스 레포 `README.md`의 API 예시는 옛 계약이에요(헤더 `secretKey`, 경로 `/{queueName}/api/queue`, 응답 `{"userId": ...}`, `{"rank": 7}`). 지금 코드와 달라요.

### 목표 아키텍처로 가려면

- "두 티어가 같은 API와 SDK를 쓴다"가 원칙이라 **메서드 시그니처는 유지**하고 내부만 바꾸면 돼요.
- 설정에 `serverUrl`을 추가하고(전용 고객은 전용 URL을 받을 수도 있어요), 식별자는 큐 이름 대신 `queueId` 기준으로 맞춰요.
- 순번 조회 반환을 `Long`에서 상태 객체(`status`, `rank`, `pollAfterSeconds`, `estimatedWaitSeconds`)로 넓혀요. 기존 메서드는 남기고 새 메서드를 추가하면 호환이 유지돼요.
- 적응형 폴링을 SDK가 대신 해주는 헬퍼(예: `awaitAdmission(uuid, callback)`)가 있으면 고객 코드가 훨씬 단순해져요.
- 상태 코드 기반 예외 계층(`FQSAuthException`, `FQSQueueClosedException`, `FQSRateLimitedException`)과 타임아웃, 재시도(조회만)를 넣어요. 예약제에서는 "운영 시간이 아님", "입장 마감", "상한 초과" 같은 새 거절 사유가 생기니 구분이 꼭 필요해요.
- `java-sdk`를 코어로 두고 `spring-sdk`가 그걸 감싸는 구조로 바꾸면 복붙이 없어져요.

---

## 12. 그 밖에

- **payment**: 카카오페이 결제 준비/승인 데모예요. 게이트웨이 라우트가 없고, DB는 Postgres(`hbm2ddl: create`), 카카오 dev 어드민 키가 yml에 커밋돼 있어요. 다른 기능과 연결이 없어요. 요금 모델(열린 질문)이 정해질 때까지는 빌드에서 빼 두는 것도 방법이에요.
- **테스트 현황**: 의미 있는 테스트는 gateway 인증(12건), 큐 소비와 이벤트(약 8건), reactive_kafka(6건), queue_manage secretKey 검증(4건)이에요. 나머지는 대부분 `@SpringBootTest contextLoads`라서 MySQL, Redis, Kafka, Eureka가 떠 있어야 통과해요. auth, user, queue_manage의 생성/종료 흐름, event_store 리플레이는 테스트가 없어요.
- **관측**: 큐 서버가 큐마다 동적으로 뜨는데 Prometheus 설정은 고정 포트 목록이라 **큐 서버 메트릭은 수집되지 않아요.** k8s로 가면 Pod 어노테이션이나 ServiceMonitor로 자동 수집할 수 있어요.
- **인프라 파일**: 루트 `docker-compose.yml`은 Postgres, `cp-kafka:latest` + ZooKeeper 조합이에요(문서에서 이미 KRaft + 버전 고정으로 결정). `dev/docker-compose.yaml`은 외부 네트워크 `ec2-user_fqs_network`에 묶여 있고 `DockerCommands`에도 같은 이름이 하드코딩돼 있어요.

---

## 13. 목표 아키텍처 대비 변경량 요약

| 모듈 | 변경 규모 | 핵심 변경 |
| --- | --- | --- |
| queue (큐 서버) | **중** | 멀티 큐 + 무상태화. Redis 키를 `queue:{id}:*`로, 진입/소비를 Lua로, 상태와 상한 확인 추가, Eureka 제거. 리액티브 뼈대와 ZPOPMIN, 이벤트 발행은 그대로 살려요 |
| queue_manage | **대** | 예약 도메인 신규, 스케줄러 신규, `QueueProvisioner`(fabric8) 신규, 생성 API 비동기화, Docker/포트 코드 삭제 |
| gateway | **중** | 라우팅 테이블 조회 필터, rate limit, 디스커버리 로케이터와 Redis 동적 라우트 제거. 인증 필터는 거의 그대로 |
| event_store | **대 (재작성)** | 아카이브 컨슈머 + Streams 통계 + 리포트 API |
| common | **소** | 중복 모듈 정리, 이벤트 스키마에 tenantId/queueId |
| auth, user | **소** | tenantId 클레임, 예외 전달, 시크릿 외부화 |
| SDK | **소~중** | serverUrl 설정, 에러 처리, 타임아웃, 상태 객체 |
| 인프라 | **대 (신규)** | k8s 매니페스트(Helm 또는 Kustomize), kind 스크립트, Strimzi, Terraform, Vault + ESO |

### 그대로 가져갈 수 있는 자산

- 게이트웨이의 secretKey/JWT 분기와 내부 헤더 위조 방지, 그리고 그 테스트
- 큐 서버의 리액티브 구조, `ZPOPMIN` 원자적 소비, "Redis가 기준, 이벤트는 실패해도 무시" 정책
- 공통 응답 포맷(`ResponseBody`)과 `ErrorCode` 체계. SDK와 이미 계약이 맞아요
- 임베디드 Kafka(KRaft) 테스트 패턴

---

## 14. 이번 분석에서 새로 확인한 것 (기존에 알려진 3건 외)

기존에 알려진 것: JWT 키 yml 커밋, 큐 서버 포트 노출, `DockerService`의 `bash -c`.

| # | 내용 | 위치 | 성격 | 고치는 난이도 |
| --- | --- | --- | --- | --- |
| 1 | 큐 종료 시 `END_QUEUE` 대신 `START_QUEUE` 발행 | `queue_manage/.../QueueService.java:141` | 버그 | 한 줄 |
| 2 | 대기열에 없는 사용자의 순번 조회가 빈 200 [추정] | `queue/.../RedisService.java:54` | 버그 | `switchIfEmpty` 한 줄 |
| 3 | 디스커버리 로케이터로 user-service 내부 API 우회 호출 [추정] | `gateway application*.yml` | 보안 | 설정 한 줄 |
| 4 | `/store` 리플레이에 큐 소유권 검사 없음 | `event_store/.../QueueController` | 보안 | 소 (어차피 재작성 대상) |
| 5 | `closeQueue`에 ROLE_ROOT 검사 미적용 | `queue_manage/.../QueueController.java:65` | 버그 (피해 없음) | 인자 추가 |
| 6 | queue_manage 재시작 시 포트 풀 초기화 [추정] | `PortManager.java:22` | 버그 | 삭제 대상 코드 |
| 7 | `docker run` 실패를 삼키고 200 반환 | `DockerService.executeCommand` | 버그 | 삭제 대상 코드 |
| 8 | 큐 이름에 서비스 예약어 허용 [추정] | `CreateQueueRequest` | 보안 | 소 |
| 9 | user-service 예외 핸들러 없음, auth가 원인을 뭉갬 | `user`, `auth/AuthService` | 품질 | 소 |
| 10 | `createIAM`에 `@Valid` 누락 | `AuthController.java` | 버그 | 한 단어 |
| 11 | 가입 이메일 unique 제약 없음 | `RootUser`, `IAMUser` | 데이터 | 소 |
| 12 | SDK 서버 주소 하드코딩, 검증 결과 무시, 상태 코드 미확인 | `FQS-sdk` | 품질 | 소~중 |
| 13 | 리플레이 로직이 종료되지 않거나 빈 결과 [추정] | `EventHandler.replay` | 버그 | 재작성 대상 |
| 14 | 만료 시각, 설정값 4종 미사용 | `Queue` 엔티티 | 미구현 | 예약 도메인으로 대체 |

6, 7, 13번처럼 목표 아키텍처에서 **지워질 코드**의 버그는 고치지 말고 넘어가는 게 효율적이에요. 1, 2, 3, 10번은 한두 줄이고 새 구조에서도 살아남는 코드라 바로 고칠 만해요.

---

## 15. 제안하는 다음 단계

1. **작은 수정 PR 하나** (반나절): 위 표의 1, 2, 3, 5, 10번 + 큐 이름 예약어 차단. [추정] 항목은 이때 테스트를 붙여서 확정해요.
2. **큐 서버 멀티 큐화** (목표 구조의 토대): `queue:{queueId}:*` 키, Lua 진입/소비, 상태와 상한 확인. Docker 방식과 공존시키지 말고 이 시점에 공유 티어 1대로 전환하는 게 깔끔해요. 로컬은 docker-compose로 "큐 서버 1 + Redis 1"만 띄우면 돼요.
3. **게이트웨이 라우팅 테이블 + queue_manage에서 Docker/포트 코드 제거**: 이 단계가 끝나면 알려진 3건 중 2건(포트 노출, `bash -c`)이 코드 삭제로 해결돼요.
4. **예약 도메인 + 스케줄러** (공유 티어 완성).
5. **이벤트 스키마와 토픽 재설계 → event_store 재작성** (아카이브, 통계). 순번 응답의 예상 대기 시간과 적응형 폴링이 여기서 붙어요.
6. **SDK 정리** (serverUrl, 에러, 타임아웃, 상태 객체).
7. **k8s 전환**: kind + 매니페스트 → `KubernetesQueueProvisioner` → Terraform EKS 검증. provisioning.md의 로드맵 0~3단계와 같아요.

2번과 3번을 먼저 하는 이유는, 큐 서버가 멀티 큐가 되면 "전용 티어 = 같은 이미지를 고객 Namespace에 한 벌 더 띄우는 것"이 돼서 뒤의 k8s 작업이 훨씬 단순해지기 때문이에요.
