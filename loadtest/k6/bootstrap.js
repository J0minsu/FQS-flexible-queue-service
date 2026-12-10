// 테스트 준비: 가입 → 로그인 → 큐 N개 생성 → /data/queues.json 저장 (plan.md 4.2, 11장).
// 실제 고객과 같은 API 로 만들어요. Redis 에 직접 써서 큐를 만들거나 상한을 우회하지 않아요.
//
//   docker compose run --rm k6 run /scripts/bootstrap.js
//   docker compose run --rm -e QUEUE_COUNT=50 -e MAX_WAITING=30000 k6 run /scripts/bootstrap.js
//
// k6 는 파일을 쓰는 API 가 없어서, setup() 이 돌려준 값을 handleSummary 에서 파일로 써요.
import http from 'k6/http';
import { check, fail, sleep } from 'k6';
import crypto from 'k6/crypto';
import { GATEWAY_URL as BASE_URL, DATA_DIR, SYSTEM_TAGS, parse, isSuccess } from './lib/config.js';

const QUEUE_COUNT = parseInt(__ENV.QUEUE_COUNT || '20', 10);
// API 상한이 30,000 이에요 (L 등급). 더 많은 대기자가 필요하면 큐 개수를 늘려요.
const MAX_WAITING = parseInt(__ENV.MAX_WAITING || '30000', 10);
const OUT = __ENV.QUEUES_FILE || 'queues.json';

export const options = {
  scenarios: {
    bootstrap: { executor: 'shared-iterations', vus: 1, iterations: 1 },
  },
  setupTimeout: '5m',
  systemTags: SYSTEM_TAGS,
  thresholds: { checks: ['rate==1'] },
};

const JSON_HEADERS = { 'Content-Type': 'application/json' };

// 스택을 막 띄운 직후에는 auth → user 호출이 503(AUTH_004)으로 실패해요. 헬스체크는 통과했어도
// Eureka 등록과 게이트웨이/Feign 의 목록 갱신(최대 수 초)이 아직이라서요. 5초 간격으로 최대 1분 다시 해요.
function withRetry(label, send) {
  let res;
  for (let i = 0; i < 12; i++) {
    res = send();
    if (res.status !== 502 && res.status !== 503 && res.status !== 0) return res;
    console.log(`[bootstrap] ${label} ${res.status}, 서비스 등록 대기 후 다시 시도 (${i + 1}/12)`);
    sleep(5);
  }
  return res;
}

export function setup() {
  const runId = `${Date.now()}${Math.floor(Math.random() * 1000)}`;
  const email = `lt${runId}@loadtest.fqs.dev`;
  // 테스트 계정 비밀번호는 실행마다 난수로 만들고 어디에도 남기지 않아요 (로그인은 이 setup 안에서만 해요).
  const password = crypto.sha256(`${runId}${Math.random()}`, 'hex').slice(0, 24);

  const signup = withRetry('signup', () => http.post(`${BASE_URL}/auth/signup`, JSON.stringify({
    groupName: `loadtest-${runId}`,
    groupLeaderName: 'loadtest',
    email,
    password,
  }), { headers: JSON_HEADERS, tags: { name: 'signup' } }));
  if (!check(signup, { 'signup 200': (r) => r.status === 200 })) {
    fail(`가입 실패: ${signup.status} ${signup.body}`);
  }

  const login = withRetry('login', () => http.post(`${BASE_URL}/auth/login/root`, JSON.stringify({ email, password }),
    { headers: JSON_HEADERS, tags: { name: 'login' } }));
  const token = login.headers['Authorization'];
  if (!check(login, { 'login 200 + Authorization 헤더': (r) => r.status === 200 && !!token })) {
    fail(`로그인 실패: ${login.status} ${login.body}`);
  }

  const auth = { headers: Object.assign({ Authorization: token }, JSON_HEADERS), tags: { name: 'create_queue' } };
  const queues = [];
  for (let i = 0; i < QUEUE_COUNT; i++) {
    const res = withRetry('create_queue', () => http.post(`${BASE_URL}/api/queue`,
      JSON.stringify({ name: `lt-${i}`, maxWaiting: MAX_WAITING }), auth));
    const body = parse(res);
    const ok = check(res, {
      'create_queue 200': (r) => r.status === 200 && isSuccess(body),
      'create_queue 응답에 queueId, secretKey': () => body && body.data && body.data.queueId && body.data.secretKey,
    });
    if (!ok) {
      fail(`큐 생성 실패 (${i}): ${res.status} ${res.body}`);
    }
    queues.push({ queueId: body.data.queueId, secretKey: body.data.secretKey, maxWaiting: MAX_WAITING });
  }

  return {
    createdAt: new Date().toISOString(),
    baseUrl: BASE_URL,
    tenantEmail: email,
    maxWaiting: MAX_WAITING,
    queues,
  };
}

export default function () {
  // 준비는 setup() 에서 끝나요.
}

export function handleSummary(data) {
  const setup = data.setup_data;
  if (!setup || !setup.queues) {
    return { stdout: '\n[bootstrap] 실패: 큐를 만들지 못했어요. 위 로그를 봐요.\n' };
  }
  return {
    [`${DATA_DIR}/${OUT}`]: JSON.stringify(setup, null, 2),
    stdout: `\n[bootstrap] 큐 ${setup.queues.length}개 (maxWaiting ${setup.maxWaiting}) → ${DATA_DIR}/${OUT}\n`
      + `            queueId ${setup.queues[0].queueId} ~ ${setup.queues[setup.queues.length - 1].queueId}\n`,
  };
}
