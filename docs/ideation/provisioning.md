# 독립 인스턴스 프로비저닝 기술 선정

> 작성: 2026-12-08 · 상태: **추천안 (검토 대기)**
>
> [architecture.md](./architecture.md)의 "B. 독립 인스턴스" 티어를 **무엇으로 띄울지** 정리한 문서예요.
> 가격과 기능은 2026년 12월 기준 공식 문서로 확인했고, 출처는 맨 아래에 있어요.

## 한 줄 결론

**고정 인프라는 Terraform으로 한 번 깔고, 고객별 인스턴스는 queue_manage가 AWS SDK for Java로 ECS Fargate 서비스를 직접 만들고 지우는 구조를 추천해요.**
로컬에서는 같은 `QueueProvisioner` 인터페이스의 Docker 구현으로 테스트해요.

Kubernetes(EKS)는 "제일 멋있는" 선택이지만, 혼자 운영하는 포트폴리오에서는 클러스터 비용과 운영 부담이 이득보다 커요. 나중에 확장 과제로 남겨두는 걸 추천해요.

---

## 전제 (지금까지 정한 것)

| 항목 | 결정 |
| --- | --- |
| 목표 | 실제로 돌아가는 포트폴리오 |
| 공유 티어 | 무상태(stateless) Spring 큐 서버 여러 대 + Redis 하나, 큐는 키로 구분 |
| 독립 티어 | **고객 단위**로 별도 스택. 고객이 가입하면 queue_manage(Spring)가 **런타임에** 생성 |
| 구조 | `QueueProvisioner` 인터페이스 + 로컬 Docker 구현 + 클라우드 구현 |
| 테스트 | 로컬에서 끝까지 돌려볼 수 있어야 함 |

핵심 요구사항은 **"API 요청 한 번에, 사람 손 없이, 수십 초~수 분 안에 고객 전용 스택이 생기고 지워진다"** 예요. 이 기준으로 후보를 봤어요.

---

## 지금 코드 상태 (출발점)

`service/queue_manage`는 지금 이렇게 동작해요.

- `DockerService`가 `ProcessBuilder("bash", "-c", "docker run ...")`로 **호스트의 docker CLI를 직접 실행**해요.
- 큐 하나마다 Redis 컨테이너 + Spring 큐 서버 컨테이너를 띄우고, `PortManager`가 Redis Set에서 포트(8080~8090, 6380~6390)를 하나씩 꺼내 써요.
- 실행 결과를 확인하지 않아요. 코드에도 `TODO. 정확하게 띄워졌는지 확인할 길이 없음. polling?`이 남아 있어요.

여기서 바로 보이는 문제가 세 가지 있어요.

1. **명령어 인젝션 위험.** 큐 이름이 `bash -c` 문자열에 그대로 들어가요. 이름에 `; rm -rf /` 같은 게 들어오면 그대로 실행돼요. 어떤 기술을 고르든 CLI 문자열 조합은 없애야 해요.
2. **상태 확인 없음.** 생성 요청과 "실제로 떴는지"가 분리돼 있지 않아요. 클라우드로 가면 생성에 수십 초가 걸리니 비동기 + 상태 조회가 필수예요.
3. **포트 기반 라우팅.** 호스트 1대 전제라 클라우드로 가면 의미가 없어져요. 엔드포인트(URL)를 라우팅 테이블에 저장하는 방식으로 바뀌어야 해요.

---

## 후보 비교

### 한눈에 보기

| 기준 | ① ECS Fargate + AWS SDK | ② EKS + fabric8 (네임스페이스/Karpenter) | ③ Terraform·Pulumi를 런타임에 실행 | ④ Crossplane |
| --- | --- | --- | --- | --- |
| 런타임 생성 적합도 | ◎ API 호출 몇 번 | ◎ k8s 리소스 생성 | △ "IaC 실행"을 API 뒤에 숨기는 구조라 무거움 | ○ k8s 리소스 생성, 다만 클라우드 리소스까지 감 |
| 생성 지연 | 수십 초~1분대 (이미지 크기에 좌우) | 노드가 있으면 수 초~수십 초, 새 노드 필요하면 1~2분 | 수 분 (plan/apply 전체) | 수십 초~수 분 (조정 루프) |
| 놀 때 비용 | **기본 0원 가까이** (ALB만). 고객 스택은 태스크 수에 비례 | 컨트롤 플레인 월 약 $73 + 노드 비용이 항상 나감 | 실행 대상(대부분 ECS)과 같음 + 상태 저장소 | EKS 비용 + Crossplane 자체 파드 |
| 로컬 테스트 | Docker 구현으로 대체 (ECS 에뮬레이션은 사실상 유료) | **kind로 거의 똑같이 재현** | Docker 구현으로 대체, IaC 자체는 테스트 어려움 | kind로 가능하지만 AWS 리소스는 못 만듦 |
| 러닝커브 | 낮음 (AWS 개념 몇 개) | 높음 (k8s 전반 + EKS + 오토스케일러) | 중간 (IaC + 상태 관리 + 실행 환경) | 매우 높음 (k8s + Crossplane 개념) |
| Java/Spring 궁합 | ◎ 공식 SDK v2 | ◎ fabric8 client 성숙 | Terraform은 Java API 없음, Pulumi는 Java 지원(CLI 필요) | k8s client로 CR 생성 |
| 포트폴리오 가치 | 높음 (실제로 많이 씀, 설명하기 쉬움) | 매우 높음 (멀티테넌트 k8s는 강력한 어필) | 중간 (특이하지만 "왜?"라는 질문이 따라옴) | 높지만 과설계로 보일 위험 |
| 혼자 운영 부담 | **낮음** | 높음 (버전 업그레이드, 애드온, 노드 관리) | 중간 | 높음 |

### ① ECS Fargate + AWS SDK for Java (추천)

queue_manage가 `software.amazon.awssdk:ecs` 클라이언트로 고객마다 **ECS 서비스 하나**를 만들어요. 서버(EC2)는 AWS가 관리하고, 우리는 "CPU 0.5, 메모리 1GB짜리 컨테이너를 1개 돌려줘"만 말하면 돼요.

**좋은 점**
- 코드가 단순해요. `RegisterTaskDefinition` → `CreateService` → `DescribeServices`로 상태 확인 → `DeleteService`. 지금 `DockerService`가 하는 일을 거의 1:1로 옮기는 수준이에요.
- **놀 때 비용이 거의 없어요.** Fargate는 초 단위 과금(최소 1분)이라, 고객 스택의 `desiredCount`를 0으로 내리면 컴퓨트 비용이 0이 돼요. 포트폴리오 데모 때만 켜고 평소엔 꺼둘 수 있어요.
- 2026년 10월에 나온 **ECS Gateway**가 ALB, 인증서, 호스트 기반 라우팅을 서비스별로 자동으로 붙여줘요. ALB 하나에 서비스 25개까지 공유하고, 게이트웨이 자체는 추가 요금이 없어요. 예전엔 직접 ALB 리스너 규칙을 만들어야 했던 부분이 사라져요.
- 업계에서 실제로 많이 쓰는 조합이라 면접에서 설명하기 쉬워요.

**아쉬운 점**
- AWS 전용이에요. 다른 클라우드로 옮기려면 구현체를 새로 짜야 해요. (인터페이스로 분리해두니 큰 문제는 아니에요.)
- 로컬에서 ECS 자체를 재현하기 어려워요. LocalStack은 2026년 3월부터 무료판에 인증 토큰이 필요해졌고, ECS 에뮬레이션은 원래 유료 기능이었어요. 그래서 로컬은 **Docker 구현으로 대체**하고, ECS 구현은 SDK 클라이언트를 목(mock)으로 단위 테스트 + 실제 AWS에서 짧게 통합 테스트하는 방식이 현실적이에요.
- Spring Boot 이미지는 커서 기동이 느려요. 이미지 레이어를 나누고(layered JAR) SOCI 인덱스를 쓰면 AWS 측정 기준 기동이 약 25% 빨라져요.

### ② EKS + fabric8 Kubernetes client

고객마다 **네임스페이스**를 만들고 그 안에 Deployment(큐 서버) + StatefulSet(Redis)을 배포해요. 격리를 더 세게 하고 싶으면 Karpenter로 고객 전용 노드를 붙여요.

**좋은 점**
- **로컬 테스트가 제일 좋아요.** 로컬에 kind(도커 안에 k8s를 띄우는 도구) 클러스터를 띄우면 클라우드와 거의 같은 코드로 테스트할 수 있어요. 구현체를 둘로 나눌 필요가 없을 정도예요.
- 멀티테넌트 k8s는 포트폴리오에서 가장 강한 어필 포인트예요.
- 클라우드 종속이 적어요. 같은 코드가 EKS, GKE, 온프렘 어디서든 돌아요.

**아쉬운 점**
- **항상 돈이 나가요.** EKS 컨트롤 플레인만 시간당 $0.10(월 약 $73)이고, 노드(EC2)도 최소 1~2대는 켜둬야 해요. 버전 지원이 끝나면 확장 지원 요금으로 시간당 $0.60(월 약 $438)까지 올라가요.
- 배울 게 많아요. Deployment, Service, Ingress, RBAC, NetworkPolicy, ResourceQuota, 오토스케일러, EKS 업그레이드까지. 큐 서비스보다 k8s 공부가 더 커질 수 있어요.
- 혼자 운영하기엔 신경 쓸 게 많아요 (노드 패치, 애드온 버전, 클러스터 업그레이드).

### ③ Terraform / Pulumi를 런타임에 실행

고객이 가입하면 queue_manage가 IaC 실행을 트리거해서 고객 전용 스택을 `apply`하는 방식이에요.

- **Terraform:** Java API가 없어서 HCP Terraform(구 Terraform Cloud) API로 run을 트리거하거나 컨테이너 안에서 CLI를 돌려야 해요. 무료 플랜은 2026년 3월에 종료되고 지금은 "관리 리소스 500개까지 무료, 동시 실행 1개" 구조예요. **동시 실행 1개**라 고객 가입이 몰리면 줄을 서요.
- **Pulumi Automation API:** Java를 정식(Stable) 지원해서 Java 코드로 스택을 만들 수 있어요. 다만 내부적으로 Pulumi CLI를 호출하기 때문에 queue_manage 컨테이너에 CLI를 같이 넣어야 하고, 상태 저장소(S3나 Pulumi Cloud)도 관리해야 해요.

**판단:** IaC는 "사람이 리뷰하고 가끔 바꾸는 인프라"에 맞는 도구예요. 고객 가입마다 plan/apply를 돌리면 느리고(수 분), 상태 파일 충돌과 실패 시 복구가 어려워져요. 결국 만드는 건 ECS 서비스라서, SDK로 직접 만드는 ①보다 단계만 늘어나요. **고정 인프라에는 쓰고, 고객별 리소스에는 쓰지 않는 걸** 추천해요.

### ④ Crossplane

k8s 클러스터 위에서 "AWS 리소스도 k8s 리소스처럼" 선언하게 해주는 도구예요. 2025년 8월 v2가 나오면서 네임스페이스 단위 구성이 쉬워졌어요.

**판단:** 결국 k8s 클러스터를 상시로 돌려야 하니 ②의 비용과 복잡도를 그대로 지고, 그 위에 Crossplane 개념(Composition, XRD, Provider)까지 배워야 해요. 플랫폼 팀이 여러 개발팀에 셀프서비스를 제공할 때 빛나는 도구라, 1인 포트폴리오에는 과해요.

---

## 추천 구조

**"정적인 건 Terraform, 동적인 건 SDK"** 로 역할을 나눠요. 실무에서도 가장 흔한 조합이에요.

```mermaid
flowchart TB
    subgraph TF["Terraform (한 번 apply, 사람이 관리)"]
        VPC[VPC / 서브넷 / 보안그룹]
        CL[ECS 클러스터]
        GWY[ECS Gateway<br/>ALB + 인증서 + 호스트 라우팅]
        ECR[ECR 이미지 저장소]
        IAM[IAM 역할]
    end

    subgraph RT["런타임 (queue_manage가 SDK로 생성/삭제)"]
        S1[고객 A 전용 ECS 서비스<br/>큐 서버 + Redis]
        S2[고객 B 전용 ECS 서비스<br/>큐 서버 + Redis]
    end

    QM[queue_manage] -->|EcsQueueProvisioner| RT
    QM -->|endpoint 저장| ROUTE[(라우팅 테이블<br/>queueId → tier, endpoint)]
    GW[FQS Gateway] --> ROUTE
    GW -->|dedicated| GWY --> S1 & S2
```

### 고객 스택 구성

- **ECS 서비스 1개 = 고객 1명.** 태스크 안에 큐 서버 컨테이너 + Redis 컨테이너를 같이 넣어요(사이드카). 같은 태스크라 `localhost:6379`로 붙어서 네트워크 설정이 단순해요.
  - 주의: Redis가 태스크 안에 있으면 태스크가 죽을 때 대기열 데이터도 같이 사라져요. 포트폴리오 단계에선 감수하고, 나중에 ElastiCache로 빼는 걸 확장 과제로 둬요.
  - 큐 서버를 여러 개로 늘리려면 Redis를 태스크 밖으로 빼야 해요. 그 전까지 고객 스택은 태스크 1개로 고정이에요.
- **크기 예시:** 1 vCPU / 2GB (ARM) 기준 시간당 약 $0.04, 하루 종일 켜두면 월 약 $29예요. `desiredCount=0`으로 내리면 0원이에요.
- **고정 비용:** ALB 1개(월 약 $16 + 트래픽)가 거의 전부예요. EKS처럼 컨트롤 플레인 요금은 없어요.

### `QueueProvisioner` 구현 스케치

[architecture.md](./architecture.md)의 인터페이스를 그대로 써요.

```java
public interface QueueProvisioner {
    ProvisionResult provision(TenantSpec spec);   // 요청만 보내고 바로 반환 (비동기)
    ProvisionStatus status(String tenantId);      // PENDING / RUNNING / FAILED / STOPPED
    void deprovision(String tenantId);
}
```

**클라우드 (`@Profile("aws")`) - `EcsQueueProvisioner`**

```java
// 1) 태스크 정의 등록: 큐 서버 + Redis 사이드카
ecs.registerTaskDefinition(r -> r
    .family("fqs-tenant-" + tenantId)
    .requiresCompatibilities(Compatibility.FARGATE)
    .networkMode(NetworkMode.AWSVPC)
    .cpu("1024").memory("2048")
    .runtimePlatform(p -> p.cpuArchitecture(CPUArchitecture.ARM64))
    .containerDefinitions(queueServer(tenantId), redisSidecar()));

// 2) 서비스 생성 (ECS Gateway에 연결해 고객 전용 호스트명을 받음)
ecs.createService(r -> r
    .cluster(clusterName)
    .serviceName("fqs-tenant-" + tenantId)
    .taskDefinition("fqs-tenant-" + tenantId)
    .desiredCount(1)
    .launchType(LaunchType.FARGATE)
    .networkConfiguration(...)
    .tags(Tag.builder().key("fqs:tenant").value(tenantId).build()));

// 3) 상태 조회: runningCount == desiredCount 이고 헬스체크 통과면 RUNNING
ecs.describeServices(r -> r.cluster(clusterName).services("fqs-tenant-" + tenantId));

// 4) 삭제: desiredCount 0 → deleteService
```

- 상태는 **스케줄러 폴링**(예: 5초마다 `PENDING`인 것만 `describeServices`)으로 시작하고, 나중에 EventBridge의 ECS 상태 변경 이벤트를 받는 방식으로 바꿀 수 있어요. 지금 코드의 TODO가 이걸로 해결돼요.
- 생성 API는 `202 Accepted` + 상태 조회 엔드포인트로 바꿔요. 고객 화면에서는 "인스턴스 준비 중" 상태를 보여줘요.
- 리소스 이름에 `tenantId`를 쓰고 태그를 붙여두면, 중간에 실패해도 같은 요청을 다시 보내서 이어서 만들 수 있어요(멱등성). 고아 리소스 청소도 태그로 찾으면 돼요.

**로컬 (`@Profile("local")`) - `DockerQueueProvisioner`**

- `bash -c "docker run ..."` 대신 **docker-java** 라이브러리로 Docker API를 직접 호출해요. 인젝션 위험이 사라지고, 컨테이너 상태를 API로 조회할 수 있어서 `status()`도 구현돼요.
- 컨테이너에 `mem_limit`을 꼭 걸어요(공유 티어 슬롯 계산과도 같은 원칙).
- 포트 대신 Docker 네트워크 안의 컨테이너 이름으로 접근하게 하면 `PortManager`가 필요 없어져요.
- 통합 테스트는 Testcontainers로 진짜 Docker 위에서 `provision → status → deprovision` 흐름을 돌려요.

### 단계별 로드맵

| 단계 | 할 일 | 끝나면 |
| --- | --- | --- |
| 0. 리팩터링 | `QueueProvisioner` 인터페이스 도입, `DockerService`를 `DockerQueueProvisioner`(docker-java)로 교체, 생성 API 비동기화 | 로컬에서 안전하게 생성/조회/삭제 가능 |
| 1. 고정 인프라 | Terraform으로 VPC, ECS 클러스터, ECS Gateway, ECR, IAM 구성 | `terraform apply` 한 번으로 AWS 바닥이 깔림 |
| 2. ECS 구현 | `EcsQueueProvisioner` + 상태 폴링 + 라우팅 테이블 연동 | 고객 가입 → 수십 초 뒤 전용 URL 동작 |
| 3. 비용 장치 | 미사용 고객 스택 `desiredCount=0` 자동 축소, 태그 기반 고아 리소스 정리 | 데모 안 할 땐 거의 0원 |
| 4. (선택) 확장 | Redis를 ElastiCache로 분리, 또는 같은 인터페이스로 `KubernetesQueueProvisioner`(kind/EKS) 추가 | "클라우드 무관하게 갈아 끼울 수 있다"를 보여줌 |

4단계의 k8s 구현은 **인터페이스 설계가 잘 됐다는 증거**로 쓰기 좋아요. 처음부터 EKS로 가는 것보다 "ECS로 먼저 동작시키고, 같은 인터페이스로 k8s 구현도 붙였다"는 스토리가 포트폴리오에서 더 설득력 있어요.

---

## 남은 질문

- [ ] 고객 스택 기본 크기 (0.5 vCPU / 1GB vs 1 vCPU / 2GB)
- [ ] 미사용 판단 기준과 자동 축소 시간 (예: 24시간 트래픽 없음)
- [ ] 고객 전용 URL 형식 (`{tenant}.dedicated.fqs.xxx` 같은 서브도메인)
- [ ] Terraform 상태 저장소 (S3 + DynamoDB 락 vs HCP Terraform 무료 플랜)

---

## 출처

- [AWS Fargate 요금](https://aws.amazon.com/fargate/pricing/) - us-east-1 ARM 기준 vCPU 시간당 약 $0.0324, GB 시간당 약 $0.0036, 초 단위 과금(최소 1분)
- [Amazon EKS 요금](https://aws.amazon.com/eks/pricing/), [EKS 요금 정리 (cloudburn)](https://cloudburn.io/blog/amazon-eks-pricing) - 클러스터당 시간당 $0.10, 확장 지원 $0.60
- [Introducing Amazon ECS Gateway (2026-10)](https://aws.amazon.com/blogs/aws/introducing-amazon-ecs-gateway-a-fully-managed-ingress-solution-for-ecs-services/) - ALB 1개당 서비스 25개, 게이트웨이 추가 요금 없음
- [Amazon ECS Express Mode (2025-11)](https://aws.amazon.com/blogs/aws/build-production-ready-applications-without-infrastructure-complexity-using-amazon-ecs-express-mode)
- [Spring Boot on Fargate with SOCI](https://aws.amazon.com/blogs/containers/start-spring-boot-applications-faster-on-aws-fargate-using-soci) - layered JAR + SOCI로 기동 약 25.6% 단축
- [Pulumi Automation API](https://www.pulumi.com/docs/iac/packages-and-automation/automation-api/) - Java Stable, 런타임에 CLI 필요
- [HCP Terraform 무료 플랜 종료 정리 (Scalr)](https://scalr.com/learning-center/hcp-terraform-free-tier-is-being-discontinued-what-you-need-to-know) - 2026-03-31 레거시 무료 플랜 종료, 리소스 500개·동시 실행 1개
- [LocalStack 2026 요금 변경](https://blog.localstack.cloud/2026-upcoming-pricing-changes/) - 2026-03-23부터 무료판에 계정·토큰 필요
- [Announcing Crossplane 2.0](https://blog.crossplane.io/announcing-crossplane-2-0/)
