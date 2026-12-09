# 🐥 FQS (Flexible Queue Service)

티켓팅처럼 순간적으로 트래픽이 몰리는 서비스에 **대기열을 붙여 주는 B2B SaaS**예요. 고객 서비스는 Java SDK로 붙고, FQS가 줄 세우기, 순번 안내, 입장 제어를 맡아요.

> *FQS is a B2B SaaS that puts a waiting room in front of high-traffic services such as ticketing. Customers integrate through a Java SDK. The docs are in Korean.*

- 원래 kimgunwooo님과 F4 팀이 함께 만든 4인 팀 프로젝트로 시작했고 ([원본 레포](https://github.com/kimgunwooo/FQS-flexible-queue-service), [발표 자료](https://www.canva.com/design/DAGU1Sn5DZs/qyF85ie-T7Vt-qavJ2KYDA/edit?utm_content=DAGU1Sn5DZs&utm_campaign=designshare&utm_medium=link2&utm_source=sharebutton)), 지금은 J0minsu가 이어받아 "실제로 돌아가는 포트폴리오"를 목표로 구조를 다시 잡고 개인적으로 개선하고 있어요.
- SDK: [J0minsu/FQS-sdk](https://github.com/J0minsu/FQS-sdk)

![service-range.png](docs/images/service-range.png)
![range-detail.png](docs/images/range-detail.png)

## 구조 한눈에

```mermaid
flowchart LR
    Client[고객 서비스 + SDK] -->|X-Secret-Key| GW[Gateway]
    Admin[고객 관리자] -->|JWT| GW
    GW -->|/auth/**| Auth[auth]
    GW -->|/api/queue/**| QM[queue_manage]
    GW -->|"/{queueId}/queue/** (공유 티어)"| Q[큐 서버 N대]
    GW -.->|전용 티어| DQ[고객 전용 큐 서버]
    QM -->|큐 메타, secret 해시 등록| R[(Redis)]
    GW -->|secret 해시 조회| R
    Q -->|"queue:{queueId}:*"| R
    Q -->|이벤트| K[(Kafka)]
    QM -->|이벤트| K
    K --> ES[event_store]
```

- **공유 티어:** 큐마다 서버를 띄우지 않아요. 무상태 큐 서버 여러 대가 Redis의 `queue:{queueId}:*` 키로 모든 큐를 처리해요. 큐를 만들면 Redis에 등록만 하니까 바로 쓸 수 있어요.
- **전용 티어 (개발 예정):** 고객 1명에게 Kubernetes Namespace 하나를 따로 띄워 줘요. 고객은 같은 API와 SDK를 쓰고, 게이트웨이가 알아서 보내요.
- **Redis가 대기열의 진실이에요.** Kafka는 기록, 아카이브, 통계용이라 발행이 실패해도 대기열 요청은 성공해요.

자세한 설계와 결정 이유는 [architecture.md](docs/ideation/architecture.md), 진행 순서는 [roadmap.md](docs/roadmap.md), 전체 작업 목록은 [backlog.md](docs/backlog.md)에 있어요.

## 사용 방법 (API)

모든 응답은 같은 모양이에요.

```json
{ "success": "true",  "data": ... }
{ "success": "false", "code": "QUEUE_006", "msg": "대기열이 가득 찼습니다. 잠시 후 다시 시도해 주세요" }
```

게이트웨이가 직접 거절할 때(401, 403, 404)도 같은 모양으로 답해요.

```json
{ "success": "false", "code": "GATEWAY_002", "msg": "이 대기열에 발급된 secretKey 가 아니거나 이미 닫힌 대기열입니다." }
```

### 1. 가입과 로그인 (관리자)

```http
POST /auth/signup
Content-Type: application/json

{ "groupName": "f4", "groupLeaderName": "구준표", "email": "jpgoo@f4.com", "password": "qwe123!@#" }
```

```http
POST /auth/login/root
Content-Type: application/json

{ "email": "jpgoo@f4.com", "password": "qwe123!@#" }
```

응답 헤더 `Authorization`에 JWT가 와요. 아래 관리 API에는 `Authorization: Bearer {JWT}`를 붙여요.

### 2. 큐 만들기, 조회, 닫기 (관리자)

```http
POST /api/queue
Authorization: Bearer {JWT}
Content-Type: application/json

{ "name": "2026 콘서트 선예매", "maxWaiting": 7500 }
```

```json
{ "success": "true", "data": { "queueId": 42, "secretKey": "Zm9v...(43자)" } }
```

- `name`은 화면 표시용이에요. 큐를 가리키는 값은 **`queueId`** 예요.
- `maxWaiting`은 동시 대기자 상한이에요. 비우면 7,500명, 최대 30,000명.
- **`secretKey`는 이 응답에서 한 번만 보여 줘요.** 서버에는 해시만 남아서 다시 조회할 수 없어요.

```http
GET   /api/queue                  # 내 큐 목록 (queueId, name, status, tier, maxWaiting, createdAt, endedAt)
PATCH /api/queue/{queueId}/close  # 큐 닫기. 이후 secretKey 는 바로 거절돼요
```

바로 만든 큐는 `ACTIVE → ENDED`로 바뀌어요. 예약으로 만든 큐는 스케줄러(15초마다)가 시각에 맞춰 `RESERVED → ACTIVE`(시작) `→ CLOSING`(입장 마감, 새 진입만 막음) `→ ENDED`(종료, 연장 없음)로 옮겨요.

#### 공유 티어 예약 (관리자)

```http
POST /api/queue/reservations
Authorization: Bearer {JWT}
Content-Type: application/json

{ "name": "2027 콘서트 선예매", "packageSize": "M",
  "startAt": "2027-01-20T19:00:00+09:00", "endAt": "2027-01-20T22:00:00+09:00",
  "admissionCloseMinutes": null }
```

```json
{ "success": "true", "data": {
    "reservation": { "reservationId": 9, "queueId": 42, "packageSize": "M", "units": 2,
                     "startAt": "2027-01-20T10:00:00Z", "endAt": "2027-01-20T13:00:00Z",
                     "admissionCloseAt": "2027-01-20T12:42:00Z", "status": "CONFIRMED" },
    "secretKey": "Zm9v...(43자)" } }
```

- 패키지 S/M/L = 1/2/4 단위 (1 단위 = 초당 입장 15명 + 동시 대기 7,500명).
- 시각은 오프셋을 붙여 보내고, 응답은 UTC예요. 15분 단위, 운영 30분~24시간.
- 예약하는 순간 `RESERVED` 큐와 `secretKey`가 생겨요. 시작 전에는 진입이 `QUEUE_005`로 거절돼요.
- 공유 티어 전체 용량은 설정값(`fqs.reservation.capacity-units`, 기본 20 단위)이고, 한 고객은 같은 시간대에 그 30%까지 잡을 수 있어요.
- 입장 마감은 비우면 운영 시간의 10%(5~30분), 직접 정하면 5~30분.

```http
GET    /api/queue/reservations                                  # 내 예약 목록
DELETE /api/queue/reservations/{reservationId}                  # 취소 (시작 7일 이내는 RESERVATION_010)
GET    /api/queue/reservations/availability?from=...&to=...     # 15분 버킷별 남은 단위 (최대 31일)
```

### 3. 대기열 (고객 서버에서, 보통 SDK로)

큐 데이터 API는 JWT 대신 `X-Secret-Key` 헤더로 인증해요. 게이트웨이가 이 키가 경로의 `queueId`에 발급된 키인지 확인해요.

| 하는 일 | 요청 | 응답 `data` |
| --- | --- | --- |
| 줄 서기 | `POST /{queueId}/queue/add` | 대기표 ID (UUID 문자열) |
| 내 순번 | `GET /{queueId}/queue/ranks?identifier={대기표 ID}` | `{status, rank, pollAfterSeconds}`. `status`는 `WAITING` 또는 `ADMITTED`, `rank`는 앞에 있는 사람 수 (0이면 맨 앞), `pollAfterSeconds`는 다음 조회까지 기다릴 초 (앞에 100명 이하 2초, 1,000명 이하 5초, 그 외 10초) |
| 입장시키기 | `POST /{queueId}/queue/consume?size={인원}` | 입장한 대기표 ID 목록 (앞에서부터, 최대 1,000명) |

```http
POST /42/queue/add
X-Secret-Key: {secretKey}
```

자주 보는 에러

| 코드 | HTTP | 뜻 |
| --- | --- | --- |
| `QUEUE_001` | 400 | 대기열에 없는 대기표예요 (잘못된 ID이거나 입장 기록이 만료됨) |
| `QUEUE_003` | 409 | 이미 입장한 대기표예요 (입장 후 10분 동안 이렇게 알려 줘요) |
| `QUEUE_005` | 409 | 지금은 줄을 설 수 없는 큐예요 (입장 마감 중이거나 아직 시작 전) |
| `QUEUE_006` | 429 | 동시 대기자 상한에 걸렸어요 |
| `GATEWAY_001` | 401 | `X-Secret-Key` 헤더가 없어요 |
| `GATEWAY_002` | 403 | 이 큐에 발급된 키가 아니거나, 이미 닫힌 큐예요 |
| `GATEWAY_003` / `GATEWAY_004` | 401 | (관리 API) 토큰이 없거나, 틀렸거나, 만료됐어요 |

## 로컬에서 돌리기

필요한 것: JDK 17, Docker

```bash
cp .env.example .env              # JWT_SECRET_KEY 등을 채워요 (값 만드는 법은 파일 안에 있어요)
docker run -d -p 6379:6379 redis:7.4-alpine
./gradlew check                    # 전체 컴파일 + 테스트 (CI 와 같은 명령)
```

- 빌드, 테스트, 작업 규칙은 [CLAUDE.md](CLAUDE.md)에 정리돼 있어요.
- 이미지를 올린 서버에서 전체를 띄울 때는 `dev/docker-compose.yaml`을 써요 (`dev/.env`에 `JWT_SECRET_KEY` 필요).
- DB 구조가 바뀐 경우 `docs/migrations/`의 SQL을 먼저 실행해요.
