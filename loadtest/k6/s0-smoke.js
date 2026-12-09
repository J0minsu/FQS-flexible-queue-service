// S0 스모크: 스크립트와 환경이 맞는지 확인해요 (plan.md 4.2). 용량을 재는 게 아니라서 닫힌 모델(VU 1명)이에요.
//
//   docker compose run --rm -e QUEUE_SERVERS=2 k6 run -o experimental-prometheus-rw /scripts/s0-smoke.js
//
// 확인하는 것
//   1. Prometheus 가 큐 서버 QUEUE_SERVERS 대, 게이트웨이, Redis, Kafka exporter 를 수집 중인지 (setup)
//   2. 사용자 여정: add → ranks(WAITING) → consume → ranks(ADMITTED). 응답 본문까지 봐요
//   3. 인증 거절: 키 없음 401(GATEWAY_001), 다른 큐의 키 403(GATEWAY_002), 없는 사용자 400(QUEUE_001)
// 체크가 하나라도 실패하면 종료 코드가 0 이 아니에요.
import http from 'k6/http';
import { check, group, sleep, fail } from 'k6';
import {
  BASE_URL, PROMETHEUS_URL, SYSTEM_TAGS, queueParams, parse, isSuccess,
} from './lib/config.js';
import { loadQueues } from './lib/queues.js';

const queues = loadQueues();
const QUEUE_SERVERS = parseInt(__ENV.QUEUE_SERVERS || '1', 10);
const ITERATIONS = parseInt(__ENV.SMOKE_ITERATIONS || '5', 10);

export const options = {
  scenarios: {
    smoke: { executor: 'per-vu-iterations', vus: 1, iterations: ITERATIONS, maxDuration: '2m' },
  },
  setupTimeout: '2m', // Prometheus 수집 대상이 다 뜰 때까지 최대 1분 기다려요
  systemTags: SYSTEM_TAGS,
  thresholds: {
    checks: ['rate==1'],
    http_req_failed: ['rate==0'],
  },
};

function promQuery(q) {
  const res = http.get(`${PROMETHEUS_URL}/api/v1/query?query=${encodeURIComponent(q)}`,
    { tags: { name: 'prometheus' } });
  const body = parse(res);
  if (!body || body.status !== 'success' || body.data.result.length === 0) return 0;
  return parseFloat(body.data.result[0].value[1]);
}

export function setup() {
  // Prometheus 는 5초마다 수집해요. 방금 띄웠으면 몇 번 기다려 줘요.
  let up = {};
  for (let i = 0; i < 12; i++) {
    up = {
      queue: promQuery('count(up{job="queue"} == 1)'),
      gateway: promQuery('count(up{job="gateway"} == 1)'),
      redis: promQuery('sum(redis_up)'),
      kafka: promQuery('count(up{job="kafka"} == 1)'),
    };
    if (up.queue === QUEUE_SERVERS && up.gateway >= 1 && up.redis >= 1 && up.kafka >= 1) break;
    sleep(5);
  }
  check(up, {
    [`Prometheus: 큐 서버 ${QUEUE_SERVERS}대 UP`]: (u) => u.queue === QUEUE_SERVERS,
    'Prometheus: 게이트웨이 UP': (u) => u.gateway >= 1,
    'Prometheus: Redis UP': (u) => u.redis >= 1,
    'Prometheus: Kafka exporter UP': (u) => u.kafka >= 1,
  });
  console.log(`[setup] Prometheus 수집 대상: ${JSON.stringify(up)}`);
}

export default function () {
  const q = queues[0];
  let userId;

  group('사용자 여정', () => {
    const add = http.post(`${BASE_URL}/${q.queueId}/queue/add`, null, queueParams(q, 'add'));
    const addBody = parse(add);
    check(add, {
      'add 200': (r) => r.status === 200 && isSuccess(addBody),
      'add 응답이 UUID': () => addBody && /^[0-9a-f-]{36}$/.test(addBody.data),
    });
    if (!addBody || !addBody.data) fail(`add 실패: ${add.status} ${add.body}`);
    userId = addBody.data;

    const rank = http.get(`${BASE_URL}/${q.queueId}/queue/ranks?identifier=${userId}`, queueParams(q, 'ranks'));
    const rankBody = parse(rank);
    check(rank, {
      'ranks 200 WAITING': (r) => r.status === 200 && rankBody.data.status === 'WAITING',
      'ranks rank >= 0, pollAfterSeconds > 0': () => rankBody.data.rank >= 0 && rankBody.data.pollAfterSeconds > 0,
    });

    // 큐에 앞사람이 남아 있을 수 있어서 내 차례가 올 때까지 입장시켜요 (FIFO 확인도 겸해요)
    let admitted = false;
    for (let i = 0; i < 50 && !admitted; i++) {
      const consume = http.post(`${BASE_URL}/${q.queueId}/queue/consume?size=100`, null, queueParams(q, 'consume'));
      const body = parse(consume);
      if (!check(consume, { 'consume 200': (r) => r.status === 200 && isSuccess(body) && Array.isArray(body.data) })) break;
      if (body.data.length === 0) break;
      admitted = body.data.includes(userId);
    }
    check(admitted, { 'consume 결과에 내 식별자가 있음': (a) => a === true });

    const after = http.get(`${BASE_URL}/${q.queueId}/queue/ranks?identifier=${userId}`, queueParams(q, 'ranks'));
    const afterBody = parse(after);
    check(after, {
      'ranks 200 ADMITTED': (r) => r.status === 200 && afterBody.data.status === 'ADMITTED',
      'ADMITTED 면 pollAfterSeconds 0': () => afterBody.data.pollAfterSeconds === 0,
    });
  });

  group('인증과 에러', () => {
    const noKey = http.post(`${BASE_URL}/${q.queueId}/queue/add`, null,
      { tags: { name: 'add' }, responseCallback: http.expectedStatuses(401) });
    check(noKey, { '키 없음 401 GATEWAY_001': (r) => r.status === 401 && (parse(r) || {}).code === 'GATEWAY_001' });

    if (queues.length > 1) {
      const other = queues[1];
      const wrongKey = http.post(`${BASE_URL}/${q.queueId}/queue/add`, null,
        { headers: { 'X-Secret-Key': other.secretKey }, tags: { name: 'add' }, responseCallback: http.expectedStatuses(403) });
      check(wrongKey, { '다른 큐의 키 403 GATEWAY_002': (r) => r.status === 403 && (parse(r) || {}).code === 'GATEWAY_002' });
    }

    const unknown = http.get(`${BASE_URL}/${q.queueId}/queue/ranks?identifier=00000000-0000-0000-0000-000000000000`,
      queueParams(q, 'ranks', { responseCallback: http.expectedStatuses(400) }));
    check(unknown, { '없는 사용자 400 QUEUE_001': (r) => r.status === 400 && (parse(r) || {}).code === 'QUEUE_001' });
  });

  sleep(1);
}
