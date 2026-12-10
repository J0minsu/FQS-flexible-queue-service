# 부하 테스트 실행 방법

계획과 판단 기준은 [docs/loadtest/plan.md](../docs/loadtest/plan.md) 에 있어요. 이 문서는 **어떻게 돌리는지**만 다뤄요.
기준 환경은 Windows + Docker Desktop(WSL2) 이고, EC2 같은 리눅스에서도 명령은 같아요.

## 지금 들어 있는 것

| 파일 | 하는 일 |
| --- | --- |
| `docker-compose.yml` | 테스트 대상(게이트웨이, 큐 서버 N대, Redis, Kafka 등) + 관측(Prometheus, Grafana, exporter) + k6 + 이미지 빌드 + `docker stats` 기록 |
| `prometheus/prometheus.yml` | 큐 서버 여러 대를 자동으로 찾아서 지표 수집 |
| `grafana/` | Prometheus 데이터소스와 대시보드 "FQS 부하 테스트" 자동 등록 |
| `k6/bootstrap.js` | 가입 → 로그인 → 큐 N개 생성 → `data/queues.json` |
| `k6/seed.js` | 큐마다 대기자 W명을 미리 줄 세우고 식별자를 `data/ids.json` 에 저장 |
| `k6/s0-smoke.js` | S0 스모크. 수집 대상 확인 + 사용자 여정 + 인증 거절 |
| `k6/s1-add.js` | S1 진입 한계 (계단식 도착률, 단계별 SLO 판정) |
| `k6/s2-ranks.js` | S2 순번 조회 한계 (정책 목표 17,600 req/s) |
| `k6/s3-consume.js` | S3 입장 size(1, 15, 100, 1000)가 지연과 다른 요청에 주는 영향 |
| `k6/lib/` | 공통 설정(SLO, 태그), 큐/식별자 읽기, 계단식 단계 계산과 결과 표 |

S4~S6 과 정합성 검사(`verify/`)는 다음 PR 에서 들어와요 (plan.md 11장의 PR 나누기).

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

이전 실행의 대기자와 이벤트가 다음 결과에 섞이지 않게, 시나리오마다 전체를 내렸다 올려요 (약 1분 30초).

```powershell
docker compose down                                   # 컨테이너만 내려요. Prometheus 기록은 남아요
docker compose up -d --wait --scale queue=1
docker compose run --rm k6 run /scripts/bootstrap.js  # Redis, MySQL 이 비었으니 큐를 다시 만들어요
```

Redis 와 Kafka 만 새로 만들면 안 돼요. 큐 서버가 옛 Redis 주소로 계속 재연결을 시도하면서 명령이 타임아웃 나요 (직접 겪었어요).

## 용량 측정 (S1~S3)

### 측정 전 체크리스트

- [ ] **IDE, 게임 런처, 브라우저 탭 여러 개 같은 무거운 프로그램을 닫았어요** (발생기와 서버가 같은 CPU 를 나눠 써요)
- [ ] 노트북이면 전원을 연결하고 Windows 전원 모드를 "최고 성능"으로
- [ ] 이번 측정의 `FQS_TAG` 가 `.env` 에 맞게 들어가 있어요 (결과 파일에 같이 남아요)
- [ ] 직전 실행 뒤에 초기화했어요

측정 중에는 다른 터미널에서 컨테이너 CPU 를 기록해 둬요. `docker stats` 의 CPU % 는 논리 코어 1개 = 100% 기준이에요.
k6 에 남는 몫(plan.md 5.2)의 80% 를 넘는 구간은 **발생기가 병목이라 무효**예요.

| 큐 서버 | 서버 쪽 CPU 상한 합 | k6 에 남는 스레드 | k6 CPU 경고선 |
| --- | --- | --- | --- |
| 1대 | 6 | 6 | 480% |
| 2대 | 8 | 4 | 320% |

```powershell
docker compose --profile stats up -d docker-stats     # docs/loadtest/results/docker-stats-<시각>.csv 에 1초마다 기록
# ... 측정 ...
docker compose --profile stats stop docker-stats
```

### 어떻게 판정하나요

S1, S2 는 도착률을 계단처럼 올려요: **워밍업 1분 → (올리기 10초 → 유지 2분) × 단계 수**.
요청마다 `stage` 태그가 붙어서 **단계마다 따로** p95, p99, 에러율을 판정해요. 실행 전체를 한 번에 보면 낮은 단계가 높은 단계의 지연을 가려서 한계가 안 보여요.

- 어느 단계든 SLO 가 깨지면 30초 뒤 실행을 멈추고 **종료 코드 99** 로 끝나요. 한계를 찾는 실험이라 마지막 단계에서 멈추는 건 정상이에요.
- 끝나면 단계별 표와 **"지속 가능 최대 처리량"**(SLO 를 지키며 유지 구간을 끝까지 버틴 가장 높은 단계)을 보여 주고, 같은 내용을 `docs/loadtest/results/<시나리오>-q<서버수>-<시각>.json` 에 남겨요.
- "발생기" 칸이 `목표 미달 또는 중단(무효)` 이면 k6 가 목표 도착률을 못 맞췄거나 그 단계 중간에 멈춘 거예요. 그 단계 숫자는 쓰지 않아요.
- SLO 출발값: add, ranks p95 100ms / p99 300ms, consume(size 15) p95 200ms, 에러율 0.1% (`k6/lib/config.js`, plan.md 7.1).

단계 값은 환경변수로 바꿀 수 있어요: `S1_START`, `S1_STEP`, `S1_STEPS`, `S2_START`, `S2_STEP`, `S2_STEPS`, `STEP_HOLD`(기본 2m), `STEP_RAMP`(기본 10s), `WARMUP`(기본 1m), 가상 사용자 수 `PRE_VUS`, `MAX_VUS`.

### S1 진입 한계 (약 20분)

```powershell
# 초기화 후. 진입은 큐 상한(30,000명)에 걸리지 않게 큐를 넉넉히 만들어요
docker compose run --rm -e QUEUE_COUNT=100 k6 run /scripts/bootstrap.js
docker compose run --rm -e QUEUE_SERVERS=1 k6 run -o experimental-prometheus-rw /scripts/s1-add.js
```

- 기본 단계: 500, 1000, ... 4000 req/s. 큐 용량 합이 계획 진입 수보다 작으면 시작 전에 멈추고 필요한 `QUEUE_COUNT` 를 알려 줘요.
- 큐 상한에 걸린 429 는 에러율에서 빼고 `add_queue_full` 로 따로 세요. 1% 를 넘으면 큐가 모자란 실행이라 다시 해요.

### S2 순번 조회 한계 (약 25분)

```powershell
# 초기화 후. 큐 20개에 7,500명씩 = 15만 명 (공유 티어 20 단위)
docker compose run --rm -e QUEUE_COUNT=20 k6 run /scripts/bootstrap.js
docker compose run --rm -e SEED_QUEUES=20 -e SEED_PER_QUEUE=7500 k6 run /scripts/seed.js
docker compose run --rm -e QUEUE_SERVERS=1 k6 run -o experimental-prometheus-rw /scripts/s2-ranks.js
```

- 기본 단계: 2,000, 4,000, ... 20,000 req/s. 정책 목표 17,600 req/s 를 넘는지 마지막 줄에 적어 줘요.
- 로컬 PC 에서는 높은 단계에서 발생기(k6)가 먼저 모자랄 수 있어요. 그러면 "목표 미달"로 표시되고, 그 구간은 EC2 에서 다시 재요.

### S3 입장 size 영향 (약 14분)

```powershell
# S2 뒤에는 반드시 초기화해요. S2 는 과부하로 끝나서, 같은 스택에 바로 이어 돌리면 연결이 전부 타임아웃 나요 (직접 겪었어요)
docker compose down
docker compose up -d --wait --scale queue=1
docker compose run --rm -e QUEUE_COUNT=20 k6 run /scripts/bootstrap.js
docker compose run --rm -e SEED_QUEUES=20 -e SEED_PER_QUEUE=7500 k6 run /scripts/seed.js
docker compose run --rm -e QUEUE_SERVERS=1 k6 run -o experimental-prometheus-rw /scripts/s3-consume.js
```

- 배경으로 순번 조회 2,000 req/s 를 계속 걸고, consume 의 size 를 1 → 15 → 100 → 1000 으로 3분씩 바꿔요.
- 결과 표에서 **size 가 커질 때 배경 순번 조회의 p99 가 얼마나 올라가는지**가 핵심이에요. consume.lua 가 도는 동안 Redis 가 다른 명령을 못 받거든요.
- 입장 기록은 10분 뒤 만료돼요. 14분짜리 실행이라 일찍 입장한 사람을 조회하면 `QUEUE_001`(400)이 나오는데, 설계대로라서 에러율에서 빼고 따로 세요.
- 배경 순번 조회 2,000 req/s 는 k6 CPU 를 많이 써요. k6 CPU 가 경고선을 넘으면 `-e S3_BG_RATE=1000` 으로 낮춰요.

### 진단: 게이트웨이를 건너뛰고 큐 서버 직접 호출

첫 기준선(2026-12-10)에서 병목이 게이트웨이(CPU 2코어 상한)였어요. 그러면 큐 서버를 늘린 효과와 Redis 의 한계가 게이트웨이에 가려져요.
`-e TARGET=direct` 를 붙이면 k6 가 `queue:19096` 으로 바로 쏴요 (큐 서버가 여러 대면 Docker DNS 가 돌려주는 IP 를 돌아가며 써요).

```powershell
docker compose run --rm -e TARGET=direct -e QUEUE_SERVERS=2 k6 run -o experimental-prometheus-rw /scripts/s2-ranks.js
```

- 결과 파일 이름에 `-direct` 가 붙어요. **대표 숫자에는 쓰지 않아요.** 게이트웨이 경유 결과와의 차이가 "게이트웨이 + secret 조회"의 비용이에요.
- bootstrap 과 seed 는 그대로 게이트웨이로 가요 (seed 는 `TARGET=direct` 를 붙이면 직접 호출로 더 빨리 채워요).

### 권장 순서 (plan.md 8장)

시나리오 사이마다 초기화(down → up → bootstrap, 필요하면 seed)를 해요.

1. 큐 서버 1대: S1 → S2 → S3
2. 큐 서버 2대(`--scale queue=2`, `-e QUEUE_SERVERS=2`): S1 → S2
3. 진단: 1대, 2대 각각 S1, S2 를 `TARGET=direct` 로
4. 같은 실행을 3번 반복해서 중앙값을 써요 (결과 문서는 다음 PR)

측정 전에는 다른 Docker 스택(예: 레포 루트의 docker-compose.yml)과 게임 런처 같은 상주 프로그램도 꺼요.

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
| 부하 중 `gateway` 나 `queue` 가 `Exited (137)` | 메모리 부족(OOM)이에요. 이미지 기본 설정이 힙을 메모리의 80% 로 잡아서 compose 에서 `-Xmx512m` 으로 묶어 두었어요 (백로그 G12). 그래도 죽으면 `docker inspect <컨테이너> --format '{{.State.OOMKilled}}'` 결과와 같이 알려 주세요 |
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
