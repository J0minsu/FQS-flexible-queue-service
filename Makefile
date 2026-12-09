.PHONY: run build test image-and-push

run:


build:


docker:
	sudo docker-compose up -d

#export $(shell cat .env | xargs)

image-and-push:
	export $(cat .env | xargs)
	./gradlew clean :service:eureka:jib
	./gradlew clean :service:gateway:gateway_server:jib
	./gradlew clean :service:user:jib
	./gradlew clean :service:auth:jib
	./gradlew clean :service:queue_manage:jib
	./gradlew clean :service:queue:jib
	./gradlew clean :service:event_store:jib

# ───────────── 부하 테스트 (loadtest/README.md) ─────────────
# Windows 에서 make 가 없으면 README 의 docker compose 명령을 그대로 쳐도 같아요.
LT = docker compose -f loadtest/docker-compose.yml
QUEUE_SERVERS ?= 1
K6_RUN = $(LT) run --rm -e QUEUE_SERVERS=$(QUEUE_SERVERS) k6 run -o experimental-prometheus-rw

.PHONY: loadtest-images loadtest-up loadtest-bootstrap loadtest-seed loadtest-s0 loadtest-s1 loadtest-s2 loadtest-s3 loadtest-reset loadtest-down

loadtest-images:      ## 현재 커밋으로 fqs/<모듈>:$FQS_TAG 이미지 빌드 (JDK 없이 Gradle 컨테이너에서)
	$(LT) --profile build run --rm image-loader

loadtest-up:          ## 테스트 대상 + 관측 스택 기동. 큐 서버 대수: make loadtest-up QUEUE_SERVERS=2
	$(LT) up -d --wait --scale queue=$(QUEUE_SERVERS)

QUEUE_COUNT ?= 20
loadtest-bootstrap:   ## 가입 → 로그인 → 큐 생성 → loadtest/data/queues.json
	$(LT) run --rm -e QUEUE_COUNT=$(QUEUE_COUNT) k6 run /scripts/bootstrap.js

loadtest-s0:          ## S0 스모크
	$(K6_RUN) /scripts/s0-smoke.js

loadtest-seed:        ## 큐마다 대기자 미리 채우기 → loadtest/data/ids.json (기본 20개 × 7,500명)
	$(LT) run --rm k6 run /scripts/seed.js

loadtest-s1:          ## S1 진입 한계. 먼저: make loadtest-reset && make loadtest-bootstrap QUEUE_COUNT=100
	$(K6_RUN) /scripts/s1-add.js

loadtest-s2:          ## S2 순번 조회 한계. 먼저: reset → bootstrap → seed
	$(K6_RUN) /scripts/s2-ranks.js

loadtest-s3:          ## S3 입장 size 영향. S2 와 같은 seed 로
	$(K6_RUN) /scripts/s3-consume.js

loadtest-reset:       ## 실행 사이 초기화: 전부 내렸다 올려요 (Prometheus 기록은 남아요). 그 뒤 bootstrap 다시
	$(LT) down
	$(LT) up -d --wait --scale queue=$(QUEUE_SERVERS)

loadtest-down:        ## 전부 내리고 볼륨(Prometheus 기록 포함)까지 삭제
	$(LT) --profile k6 --profile build down -v
