# FQS 로드맵

> 최종 수정: 2026-12-08
>
> **안내:** 항목 단위 작업과 우선순위는 [backlog.md](./backlog.md)가 기준이에요. 이 문서는 단계 순서만 다뤄요. 0, 1단계는 PR #3~#8로 코드가 올라가 리뷰를 기다리고 있어요.
>
> 설계의 "무엇을, 왜"는 [architecture.md](./ideation/architecture.md)와 [provisioning.md](./ideation/provisioning.md)에 있어요. 이 문서는 **"어떤 순서로"** 만 다뤄요.
> 단계가 끝나면 체크하고, 순서나 범위가 바뀌면 아래 [변경 기록](#변경-기록)에 한 줄 남겨요.

## 한눈에 보기

```mermaid
flowchart LR
    S0[0. 안전망과 보안 정리] --> S1[1. 공유 큐 서버 전환]
    S1 --> S2[2. kind 배포 + Vault]
    S2 --> S3[3. Provisioner + fabric8]
    S1 --> S4[4. 예약 기능]
    S2 --> S5[5. Kafka 아카이브 + 통계]
    S3 --> S6[6. EKS 검증]
    S4 --> S6
    S5 --> S6
```

- 4단계(예약)는 1단계만 끝나면 시작할 수 있어요. 2, 3단계와 병렬로 진행해도 돼요.
- 6단계(EKS)는 돈이 드는 유일한 단계라, 나머지가 kind에서 다 돈 다음에 한 번에 검증해요.

| 단계 | 목표 한 줄 | 사전 준비 (사람 몫) | 상태 |
| --- | --- | --- | --- |
| 0 | 리팩터링 전에 안전망을 깔고 급한 보안 구멍을 막는다 | 키 교체 (JWT, 카카오) | 리뷰 대기 |
| 1 | 큐마다 컨테이너 대신 무상태 공유 큐 서버 + 큐별 Redis 키 | 없음 | 리뷰 대기 (rate limit, 적응형 폴링은 2차로) |
| 2 | 전체 서비스를 kind 위에 올리고 시크릿을 Vault로 옮긴다 | 로컬 개발 환경 (WSL2, Docker, kind, kubectl, helm) | 대기 |
| 3 | 고객 전용 환경을 fabric8로 Namespace 단위 생성 | 없음 | 대기 |
| 4 | 공유 티어 시간대 예약 | 없음 | 대기 |
| 5 | Kafka 이벤트 아카이브, 리포트, 실시간 통계 | 없음 | 대기 |
| 6 | 같은 코드가 EKS에서도 도는 걸 증명하고 destroy | AWS 계정, Budgets 알림, IAM 사용자 | 대기 |

---

## 0. 안전망과 보안 정리

리팩터링이 크니까, 깨진 걸 바로 알 수 있는 장치부터 깔아요.

**할 일**
- [x] CI: PR마다 `./gradlew check` (GitHub Actions, Redis 서비스 컨테이너)
- [x] `CLAUDE.md` 하네스: 빌드/테스트 명령, 모듈 지도, 규칙, 결정 요약
- [x] 설계 문서(`docs/ideation/`)를 레포에 커밋
- [x] **JWT 키 교체:** (코드 쪽 완료. 새 키 발급과 주입은 사람 몫) `application.yml`에 평문으로 커밋된 키는 Git 히스토리에 남아 있으니 유출된 걸로 보고 새로 발급해요. 값은 환경변수로 주입하고, yml에는 `${...}` 자리만 남겨요. Vault는 2단계에서 붙여요.
- [x] ~~**큐 서버 포트 노출 제거:**~~ (로컬 전용이라 건너뛰고, 1단계에서 코드째 삭제) `DockerCommands`의 `-p` 옵션을 빼서 게이트웨이를 거치지 않는 직접 호출을 막아요. 1단계에서 이 코드 자체가 사라지지만, 그 전까지의 구멍을 막는 작은 수정이에요.
- [x] (작음) secretKey Redis 키에 prefix 붙이기 → 1단계에서 `secret:{sha256}` 해시로
- [x] (작음) SDK가 시작할 때 validate 응답을 확인하게 하기 (FQS-sdk 레포)

**끝나면:** PR에 초록불/빨간불이 뜨고, 레포에 평문 시크릿이 없어요.

## 1. 공유 큐 서버 전환

지금은 큐 하나마다 Spring 서버 + Redis 컨테이너를 띄워요. 이걸 **무상태 큐 서버 N대 + 공유 Redis의 `queue:{queueId}:*` 키**로 바꿔요. 포트 하드코딩(8080~8090, 최대 11개)과 큐 단위 스케일 불가가 같이 사라져요.

**할 일**
- [x] 큐 서버가 요청 경로의 queueId로 Redis 키를 고르게 변경 (단일 큐 가정 제거)
- [x] 큐 생성 = 컨테이너 기동 → 키와 설정 등록으로 변경 (거의 즉시)
- [x] 라우팅 테이블 (`queueId → tier, endpoint`) 도입, Gateway가 이걸 보고 라우팅 (`secret:{sha256}` 해시에 같이 담았어요)
- [ ] 큐당 상한: ~~최대 대기자 수~~ (완료), 요청 rate limit (남음)
- [ ] 대기 순번 조회를 적응형 폴링으로 (순번이 뒤일수록 간격을 늘림)
- [x] `bash -c "docker run ..."` 경로 제거 (명령어 인젝션 위험도 같이 제거)
- [x] docker-compose의 Kafka를 버전 고정 + KRaft로 변경

**끝나면:** 로컬 docker-compose에서 큐를 20개 만들어도 컨테이너가 늘지 않고, 큐 서버를 2대 띄워도 순번이 꼬이지 않아요.

## 2. kind 배포 + Vault

로컬 PC의 kind 클러스터에 전체 서비스를 올려요. 여기서부터 Kubernetes 위에서 개발해요.

**할 일**
- [ ] 서비스별 k8s 매니페스트 (Deployment, Service). Helm 차트 또는 Kustomize 중 택1
- [ ] Kafka는 Strimzi 오퍼레이터로 (KRaft, 브로커 1, RF 1, 4.x 특정 버전 고정)
- [ ] Redis, PostgreSQL 배포
- [ ] **Vault + External Secrets Operator(ESO):** Vault에 JWT 키 등을 넣고, ESO가 k8s Secret으로 동기화, 앱은 환경변수로 읽어요. 앱 코드는 Vault를 몰라도 돼요.
- [ ] Eureka를 k8s Service 디스커버리로 대체할지 결정 (k8s가 같은 역할을 해요)
- [ ] CI에 통합 테스트 잡 추가 (`-PincludeIntegration`, 필요하면 CI 안에서 kind)

**사전 준비:** WSL2 + Docker Desktop (메모리 최소 8GB, 권장 12GB), kind, kubectl, helm

**끝나면:** `kind create cluster` 한 번과 배포 명령 몇 개로 전체가 뜨고, SDK 예제가 kind 위의 게이트웨이로 붙어요.

## 3. Provisioner + fabric8 (독립 인스턴스)

고객 전용 환경을 **고객 1명 = Namespace 1개**로 띄워요. 자세한 설계는 [provisioning.md](./ideation/provisioning.md)에 있어요.

**할 일**
- [ ] `QueueProvisioner` 인터페이스 (`provision` / `status` / `deprovision`)
- [ ] `KubernetesQueueProvisioner`: Namespace, ResourceQuota, Redis, 큐 서버 Deployment, Service, HPA를 `serverSideApply`로 생성
- [ ] 생성 API 비동기화 (요청 → 상태 폴링)
- [ ] 라우팅 테이블에 dedicated 엔드포인트 등록, Ingress로 노출
- [ ] 단위 테스트는 fabric8 목 서버, 통합 테스트는 kind에서 생성 → 조회 → 삭제

**끝나면:** 고객 가입 → 전용 Namespace 생성 → SDK가 그 고객 환경으로 라우팅되는 데모가 kind에서 돌아요.

## 4. 예약 기능 (공유 티어)

**할 일**
- [ ] 15분 버킷 용량 카운터, 예약 구간 전체를 한 트랜잭션에서 조건부 증가 (마지막 슬롯 동시성 제어)
- [ ] 패키지 S/M/L = 1/2/4 단위 (1 단위 = 초당 입장 15명 + 동시 대기자 7,500명)
- [ ] 운영 시간 15분 단위, 최소 30분, 최대 24시간
- [ ] 고객당 동시 예약 한도 30%, 시작 7일 이내 취소 불가
- [ ] 예약 시작 시 큐 활성화, 입장 마감(운영 시간의 10%, 5~30분), 종료 시 칼같이 종료
- [ ] 패키지별 처리량 한도를 rate limit으로 강제 (noisy neighbor 방지)

**끝나면:** 같은 시간대 마지막 슬롯에 동시 예약 100건을 보내도 초과 예약이 0건이에요.

## 5. Kafka 아카이브 + 실시간 통계

**할 일**
- [ ] 토픽 재설계: `fqs.queue-events`, 키 `{tenantId}:{queueId}`. 큐별 토픽 생성 코드와 Streams `foreach` fan-out 제거
- [ ] 보존 기간 3일
- [ ] event_store가 `{tenant}/{queue}/{date}.jsonl`에 append, 큐 종료 시 압축해서 보관 (로컬: PV 또는 MinIO)
- [ ] 리포트 다운로드: 요약 CSV + 원본 jsonl.gz, 1년 보관
- [ ] Kafka Streams: 큐별 분당 진입 수(1분 텀블링 윈도우), 예상 대기 시간
- [ ] 전용 고객용 접두사 토픽 + prefix ACL, 고객별 quota

**끝나면:** 큐 하나를 열고 닫으면 리포트 파일이 생기고, 대기 화면에 예상 대기 시간이 보여요.

## 6. EKS 검증

돈이 드는 단계라 **시나리오를 미리 준비해 두고 한 번에** 돌려요.

**할 일**
- [ ] Terraform: VPC, EKS, 노드그룹, ECR. 리소스에 `fqs:env=verify` 태그
- [ ] 시크릿: AWS Secrets Manager + ESO (앱 코드는 kind와 같음). KMS는 암호화 키 용도
- [ ] 아카이브 저장소를 S3로 (90일 후 Glacier)
- [ ] Strimzi Kafka 브로커 3, RF 3, `min.insync.replicas=2`
- [ ] 검증 시나리오 실행 → 결과 기록 → `terraform destroy`

**사전 준비:** AWS 계정, Budgets 알림 (예: $10), 루트 대신 작업용 IAM 사용자

**끝나면:** "같은 코드가 kind와 EKS에서 모두 돈다"는 기록(스크린샷, 로그)이 남고, AWS에는 아무것도 안 남아요.

---

## 나중에 (선택)

- Karpenter로 고객 전용 노드, NetworkPolicy로 고객 간 통신 차단
- `EcsQueueProvisioner` 대안 구현
- 단계별 환불, 노쇼 처리, 대기 예약, 피크 요금

## 아직 정할 것

단계에 들어가기 전에 정하면 돼요.

| 질문 | 필요한 단계 |
| --- | --- |
| 매니페스트 관리: Helm vs Kustomize | 2 |
| Eureka 유지 vs k8s Service로 대체 | 2 |
| 고객 스택 기본 크기 (ResourceQuota, requests/limits) | 3 |
| HPA 기준 지표 (CPU vs 대기자 수) | 3 |
| 외부 노출: Ingress vs Gateway API, 고객 전용 URL 형식 | 3 |
| 고객 전용 환경 Redis: 관리형 vs 컨테이너 | 3, 6 |
| 요금 모델: 슬롯 시간 vs 트래픽 | 4 |
| Terraform 상태 저장소: S3 + 락 vs HCP Terraform | 6 |
| EKS 검증 때 NAT 게이트웨이 생략 여부 | 6 |

## 변경 기록

| 날짜 | 변경 |
| --- | --- |
| 2026-12-08 | 최초 작성 |
| 2026-12-08 | backlog.md로 우선순위 확정. 0단계의 "큐 서버 포트 노출 제거"는 로컬 전용이라 건너뛰고 1단계에서 코드째 삭제. 1단계의 rate limit, 적응형 폴링은 P2로 미룸 |
| 2026-12-09 | 부하 테스트(G8) 대표 숫자는 EC2 2대(docker compose)에서 재측정하기로 함. "돈이 드는 단계는 6단계뿐"의 예외로, 몇 시간 쓰고 바로 지워요. 계획: [loadtest/plan.md](./loadtest/plan.md) |
