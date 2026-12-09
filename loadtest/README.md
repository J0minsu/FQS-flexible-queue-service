# 부하 테스트 실행 방법

계획과 판단 기준은 [docs/loadtest/plan.md](../docs/loadtest/plan.md) 에 있어요. 이 문서는 **어떻게 돌리는지**만 다뤄요.
기준 환경은 Windows + Docker Desktop(WSL2) 이고, EC2 같은 리눅스에서도 명령은 같아요.

## 지금 들어 있는 것 (1차: 환경 + 스모크)

| 파일 | 하는 일 |
| --- | --- |
| `docker-compose.yml` | 테스트 대상(게이트웨이, 큐 서버 N대, Redis, Kafka 등) + 관측(Prometheus, Grafana, exporter) + k6 + 이미지 빌드 |
| `prometheus/prometheus.yml` | 큐 서버 여러 대를 자동으로 찾아서 지표 수집 |
| `grafana/` | Prometheus 데이터소스와 대시보드 "FQS 부하 테스트" 자동 등록 |
| `k6/bootstrap.js` | 가입 → 로그인 → 큐 N개 생성 → `data/queues.json` |
| `k6/s0-smoke.js` | S0 스모크. 수집 대상 확인 + 사용자 여정 + 인증 거절 |
| `k6/lib/` | 공통 설정(SLO, 태그), 큐 목록 읽기 |

S1 이후 시나리오(`seed.js`, S1~S6, `verify/`)는 다음 PR 에서 들어와요 (plan.md 11장의 PR 나누기).

## 먼저 알아 두면 좋은 개념

처음 보는 인프라 용어가 많아서 짧게 정리했어요.

- **docker compose:** 컨테이너 여러 개를 YAML 파일 하나로 같이 띄우는 도구예요. 같은 파일의 컨테이너끼리는 서비스 이름으로 서로를 찾아요 (`redis:6379`, `gateway:19091`). 백엔드 개발에서 쓰던 로컬 DB 띄우기의 확장판이라고 보면 돼요.
- **`--scale queue=2`:** 같은 이미지로 `queue` 컨테이너를 2개 띄워요. 둘 다 Eureka 에 등록되고, 게이트웨이가 번갈아 보내요 (라운드 로빈).
- **CPU 상한 (`deploy.resources.limits.cpus`):** 컨테이너가 쓸 수 있는 CPU 를 "논리 코어 2개 분량"처럼 묶어요. 이걸 걸어야 결과를 "큐 서버 1대(2 vCPU)가 초당 N건"이라고 말할 수 있어요. 안 걸면 "내 PC 에서"가 돼서 다른 사람이 재현할 수 없어요.
- **profile:** `profiles: ["k6"]` 처럼 표시한 서비스는 평소 `up` 에서는 안 뜨고, 필요할 때만 `run` 으로 실행해요. k6 와 이미지 빌드가 그래요.
- **Prometheus:** 각 서버의 `/actuator/prometheus` 주소를 5초마다 긁어 와서(scrape) 시간별로 저장하는 지표 DB 예요. 큐 서버는 몇 대가 뜰지 모르니, Docker 내장 DNS 에 `queue` 를 물어서 나오는 IP 를 전부 수집해요 (`dns_sd_configs`).
- **exporter:** Redis, Kafka 는 스스로 Prometheus 형식 지표를 안 내놔서, 옆에 붙어 지표를 번역해 주는 작은 컨테이너예요 (`redis-exporter`, `kafka-exporter`).
- **remote write:** 보통은 Prometheus 가 긁어 가는데, k6 는 반대로 자기 결과를 Prometheus 로 밀어 넣어요 (`-o experimental-prometheus-rw`). 그래서 "보낸 요청"과 "서버 CPU"가 같은 시간축에 그려져요.
- **Grafana:** Prometheus 에 쿼리해서 그래프로 보여 주는 화면이에요.

## 처음 한 번만: 준비

### 1. Docker Desktop 확인

- Docker Desktop 이 켜져 있고 WSL2 엔진을 쓰는지 확인해요 (Settings → General → "Use the WSL 2 based engine").
- 자원 한도는 지금 기본값(CPU 12, 메모리 15.2GiB)으로 충분해요. 전체 컨테이너 메모리 상한 합이 약 12GB 예요.
- PowerShell 에서 `docker version` 과 `docker compose version` 이 둘 다 나오면 돼요.

### 2. 환경변수 파일 만들기

```powershell
cd D:\repositories\FQS-flexible-queue-service\loadtest
Copy-Item .env.example .env
notepad .env
```

`.env` 에 세 값을 채워요. **이 파일은 커밋하지 않아요** (`.gitignore` 에 이미 있어요).

```powershell
# JWT_SECRET_KEY 값 만들기 (16진수 128자). 출력된 문자열을 붙여 넣어요
-join ((1..64) | % { '{0:x2}' -f (Get-Random -Max 256) })

# FQS_TAG 에 넣을 커밋 SHA. 결과 문서에 이 값을 적어요
git rev-parse --short HEAD
```

`MYSQL_ROOT_PASSWORD` 는 아무 값이나 넣어요 (이 compose 안에서만 써요).

### 3. 이미지 만들기

현재 커밋 코드로 서비스 이미지 6개(`fqs/eureka`, `fqs/gateway_server`, `fqs/auth`, `fqs/user`, `fqs/queue_manage`, `fqs/queue`)를 만들어요.
**PC 에 JDK 를 설치하지 않아도 돼요.** Gradle 이 든 컨테이너 안에서 빌드하고(`image-builder`), 결과 파일을 Docker 에 올려요(`image-loader`).

```powershell
cd D:\repositories\FQS-flexible-queue-service\loadtest
docker compose --profile build run --rm image-loader
```

- 처음에는 의존성을 내려받느라 5~10분 걸려요 (Ryzen 5 7600 PC 에서 5분 30초). 두 번째부터는 `gradle-cache` 볼륨 덕분에 빨라져요.
- 코드를 바꾸거나 다른 커밋을 재려면 `.env` 의 `FQS_TAG` 를 바꾸고 다시 실행해요.
- `docker images fqs/*` 로 6개가 보이면 성공이에요.

## 매번: 띄우고, 준비하고, 쏘기

**측정 전에 무거운 프로그램(IDE, 게임 런처, 브라우저 탭 여러 개)을 닫아요.** 부하 발생기(k6)와 서버가 같은 PC 의 CPU 를 나눠 쓰기 때문에, 다른 프로그램이 CPU 를 쓰면 숫자가 흔들려요.

```powershell
cd D:\repositories\FQS-flexible-queue-service\loadtest

# 1) 띄우기. 큐 서버 대수는 --scale 로 (로컬은 1 또는 2. 4대는 EC2 에서만)
docker compose up -d --wait --scale queue=2

# 2) 테스트용 계정과 큐 만들기 → data/queues.json
docker compose run --rm k6 run /scripts/bootstrap.js

# 3) 스모크 (QUEUE_SERVERS 는 위 --scale 값과 같게)
docker compose run --rm -e QUEUE_SERVERS=2 k6 run -o experimental-prometheus-rw /scripts/s0-smoke.js
```

- `--wait` 는 모든 서비스의 헬스체크가 통과할 때까지 기다려요. 보통 1~2분 걸려요. 자바 서비스 6개가 뜨는 시간이에요.
- 스모크가 끝에 `✓ 'rate==1' rate=100.00%` 를 보여 주고 종료 코드 0 이면 통과예요. 체크가 하나라도 실패하면 종료 코드가 0 이 아니에요.
- bootstrap 옵션: `-e QUEUE_COUNT=50 -e MAX_WAITING=30000` (기본 20개, 30,000명). 큐 하나의 상한이 API 로 30,000명이라, 대기자가 더 필요하면 큐 개수를 늘려요.

### 화면으로 보기

| 주소 | 무엇 |
| --- | --- |
| http://localhost:3000 | Grafana. 첫 화면이 "FQS 부하 테스트" 대시보드예요 (로그인 없음) |
| http://localhost:9090/targets | Prometheus 수집 대상. `queue` 가 `--scale` 수만큼 UP 이어야 해요 |
| http://localhost:19091 | 게이트웨이 (직접 curl 로 확인할 때) |

대시보드는 위에서부터 "보낸 쪽(k6) → 받은 쪽(큐 서버, 게이트웨이) → Kafka 발행과 아웃박스 → Redis, Kafka 브로커" 순서예요. 병목을 찾을 때는 k6 지연이 꺾이는 순간에 아래 줄에서 무엇이 먼저 100% 에 닿았는지를 봐요.

### 큐 서버 대수 바꾸기

```powershell
docker compose up -d --wait --scale queue=1
```

줄이면 컨테이너가 내려가고, 게이트웨이는 5~10초 안에 남은 서버로만 보내요 (Eureka 갱신 주기를 5초로 줄여 놨어요).

### 실행 사이 초기화

이전 실행의 대기자와 이벤트가 다음 결과에 섞이지 않게, 시나리오마다 Redis 와 Kafka 를 새로 만들어요.

```powershell
docker compose up -d --force-recreate --renew-anon-volumes redis kafka kafka-init
docker compose run --rm k6 run /scripts/bootstrap.js   # 큐 메타가 Redis 와 같이 지워져서 큐를 다시 만들어요
```

### 끄기

```powershell
docker compose down        # 컨테이너만 내려요. Prometheus 기록은 남아요
docker compose down -v     # Prometheus 기록, Gradle 캐시까지 전부 지워요
```

## 이 환경이 운영과 다른 점 (결과 문서에 적어요)

- `event_store`, `payment`, Loki 는 띄우지 않아요. 요청 경로가 아니라서요. Kafka 토픽은 `kafka-init` 이 파티션 3개로 미리 만들어요 (운영에서는 event_store 가 만들어요).
- Kafka 브로커 1대, 복제 1. Redis 1대, 디스크 저장 꺼짐.
- 관리용 서비스(eureka, auth, user, queue_manage, mysql)는 요청 경로 밖이라 CPU 0.5~1 로 묶어 두었어요. 대부분 쉬고 있어요.
- 게이트웨이의 관리 포트(`19191`)를 따로 열어서 Prometheus 가 인증 없이 지표를 읽어요. 이 포트는 호스트에 열지 않아요.
- 서비스 이미지에 박힌 `-Dspring.profiles.active=dev` 대신 기본 `application.yml` 을 쓰고, 주소 같은 값은 compose 의 환경변수로 덮어써요.

## 문제가 생기면

| 증상 | 원인과 해결 |
| --- | --- |
| `JWT_SECRET_KEY 가 필요해요` | `loadtest/.env` 가 없거나 값이 비었어요. 위 2번 |
| `--wait` 가 `container ... is unhealthy` 로 끝남 | `docker compose logs <서비스>` 로 원인 확인. 메모리 부족이면 `docker inspect <컨테이너> --format '{{.State.OOMKilled}}'` 가 true 예요 |
| bootstrap 이 `/data/queues.json 이 없어요` | bootstrap 을 먼저 돌려요 |
| 스모크의 `Prometheus: 큐 서버 N대 UP` 만 실패 | `QUEUE_SERVERS` 와 `--scale` 값이 다르거나, 방금 늘려서 아직 수집 전이에요. 10초 뒤 다시 |
| k6 가 `error setting rlimit` | 호스트가 파일 디스크립터 한도 65536 을 허용하지 않아요. `.env` 에 `K6_NOFILE=20000` 처럼 낮춰요 |
| k6 가 `experimental-prometheus-rw output has been deprecated` 경고 | k6 v3 에서 빠질 예정이라는 안내예요. 2.4.0 에서는 동작해요 (백로그 G10) |
| Git Bash 에서 `/scripts/...` 경로가 `C:/Program Files/Git/scripts/...` 로 바뀌어 실패 | Git Bash(MSYS)가 `/` 로 시작하는 인자를 Windows 경로로 바꿔요. PowerShell 을 쓰거나, Git Bash 에서는 명령 앞에 `MSYS_NO_PATHCONV=1` 을 붙여요 |
| 이미지 빌드가 너무 느림 | Windows 드라이브(D:)를 컨테이너에 마운트하면 파일 접근이 느려요. 레포를 WSL 안(`\\wsl$\...`)에 클론하면 빨라져요 |

## 버전 (결과 문서에 그대로 적어요)

| 구성 요소 | 버전 |
| --- | --- |
| k6 | `grafana/k6:2.4.0` |
| Redis | `redis:7.4-alpine` |
| Kafka | `apache/kafka:4.3.1` (KRaft) |
| MySQL | `mysql:8.4.13` |
| Prometheus | `prom/prometheus:v3.16.0` |
| Grafana | `grafana/grafana:13.3.3` |
| redis_exporter | `oliver006/redis_exporter:v1.99.0` |
| kafka-exporter | `danielqsj/kafka-exporter:v1.12.0` |
| 서비스 베이스 이미지 | `amazoncorretto:17` (jib), 빌드는 `gradle:8.10.2-jdk17` |
