// S3 입장 한계: consume 한 번에 꺼내는 인원(size)이 지연과 Redis 멈춤에 주는 영향 (plan.md 4.2, 10장).
//
//   준비: bootstrap (큐 20개) → seed (큐마다 7,500명). S2 를 같은 seed 로 먼저 돌려도 돼요 (S2 는 입장시키지 않아요)
//   docker compose run --rm -e QUEUE_SERVERS=1 k6 run -o experimental-prometheus-rw /scripts/s3-consume.js
//
// consume.lua 는 꺼낸 인원만큼 Lua 안에서 아웃박스 XADD 를 해요. Redis 는 스크립트가 도는 동안 다른 명령을
// 못 받아서, size 가 크면 다른 요청(순번 조회)이 밀려요. 그래서 배경으로 순번 조회 2,000 req/s 를 계속 걸고
// size 단계(1 → 15 → 100 → 1000)마다 consume 지연과 배경 순번 조회의 p99 를 같이 봐요.
//
// size 마다 호출 빈도를 다르게 해서 미리 채운 대기자(15만 명)가 바닥나지 않게 했어요.
//   size 1: 초당 20회 · size 15: 초당 20회 (= 정책의 초당 입장 300명) · size 100: 초당 2회 · size 1000: 5초에 1회
//   각 3분이면 약 13만 명을 입장시켜요.
import http from 'k6/http';
import exec from 'k6/execution';
import { Counter, Rate } from 'k6/metrics';
import { BASE_URL, DNS, SYSTEM_TAGS, SLO, queueParams, parse } from './lib/config.js';
import { loadQueues, loadIds } from './lib/queues.js';
import { resultPath, resultMeta } from './lib/steps.js';

const queues = loadQueues();
const ids = loadIds();
const seededQueues = Math.max(...ids.map((e) => e.q)) + 1;

const HOLD_SEC = parseInt(__ENV.S3_HOLD_SECONDS || '180', 10);
const GAP_SEC = 15; // 단계 사이 쉬는 시간 (앞 단계의 꼬리가 다음 단계에 섞이지 않게)
const WARMUP_SEC = parseInt(__ENV.S3_WARMUP_SECONDS || '60', 10);
const BG_RATE = parseInt(__ENV.S3_BG_RATE || '2000', 10);

const PHASES = [
  { size: 1, rate: 20, timeUnit: '1s' },
  { size: 15, rate: 20, timeUnit: '1s' },
  { size: 100, rate: 2, timeUnit: '1s' },
  { size: 1000, rate: 1, timeUnit: '5s' },
];
PHASES.forEach((p, i) => { p.startSec = WARMUP_SEC + i * (HOLD_SEC + GAP_SEC); });
const TOTAL_SEC = WARMUP_SEC + PHASES.length * (HOLD_SEC + GAP_SEC);

const admitted = new Counter('consume_admitted_users');
// 입장 기록은 admitted-ttl(10분) 뒤 사라져서, 일찍 입장한 사람을 조회하면 QUEUE_001(400, 대기열에 없음)이에요.
// S3 는 14분이라 뒤쪽 단계에서 생겨요. 설계대로의 응답이라 에러율에서 빼고 따로 세요.
const ranksExpired = new Counter('ranks_admitted_expired');
// 그 밖의 4xx/5xx 는 진짜 실패예요.
const ranksUnexpected = new Rate('ranks_unexpected_error');
const EXPECT_2XX_OR_400 = http.expectedStatuses({ min: 200, max: 299 }, 400);
const emptyConsume = new Counter('consume_empty');

function phaseNow() {
  // 배경 시나리오는 테스트 시작과 같이 시작해서, 그 경과 시간으로 지금 어느 size 단계인지 알 수 있어요.
  const t = (Date.now() - exec.scenario.startTime) / 1000;
  if (t < WARMUP_SEC) return 'warmup';
  for (const p of PHASES) {
    if (t >= p.startSec && t < p.startSec + HOLD_SEC) return `size${p.size}`;
  }
  return 'gap';
}

const scenarios = {
  background_ranks: {
    executor: 'constant-arrival-rate',
    exec: 'backgroundRanks',
    rate: BG_RATE,
    timeUnit: '1s',
    duration: `${TOTAL_SEC}s`,
    preAllocatedVUs: parseInt(__ENV.PRE_VUS || '300', 10),
    maxVUs: parseInt(__ENV.MAX_VUS || '2000', 10),
  },
};
const thresholds = {};
for (const p of PHASES) {
  scenarios[`consume_${p.size}`] = {
    executor: 'constant-arrival-rate',
    exec: 'consume',
    startTime: `${p.startSec}s`,
    duration: `${HOLD_SEC}s`,
    rate: p.rate,
    timeUnit: p.timeUnit,
    preAllocatedVUs: 20,
    maxVUs: 200,
    env: { SIZE: String(p.size) },
    tags: { size: String(p.size) },
  };
  // 정책 크기(15)만 SLO 로 판정하고, 나머지는 기록용이에요 (요약에 남기려고 항상 참인 조건을 걸어요)
  thresholds[`http_req_duration{name:consume,size:${p.size}}`] = p.size === 15 ? [`p(95)<${SLO.consumeP95}`] : ['max>=0'];
  thresholds[`http_req_failed{name:consume,size:${p.size}}`] = [`rate<${SLO.errorRate}`];
  thresholds[`consume_admitted_users{size:${p.size}}`] = ['count>=0'];
  thresholds[`consume_empty{size:${p.size}}`] = ['count>=0'];
  thresholds[`http_req_duration{name:ranks,phase:size${p.size}}`] = ['max>=0'];
}
thresholds['http_req_duration{name:ranks,phase:warmup}'] = ['max>=0'];
thresholds.ranks_unexpected_error = [`rate<${SLO.errorRate}`];
thresholds.ranks_admitted_expired = ['count>=0'];

export const options = {
  scenarios,
  systemTags: SYSTEM_TAGS,
  dns: DNS,
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  thresholds,
};

export function setup() {
  const need = PHASES.reduce((s, p) => s + p.size * p.rate * HOLD_SEC / (p.timeUnit === '5s' ? 5 : 1), 0);
  console.log(`[S3] 약 ${Math.round(TOTAL_SEC / 60)}분. 계획 입장 ${need}명, 미리 채운 대기자 ${ids.length}명, 배경 순번 조회 ${BG_RATE} req/s`);
  if (need > ids.length) {
    console.warn(`[S3] 대기자가 모자라서 뒤 단계에서 빈 consume 이 나와요. seed 를 더 크게 하거나 S3_HOLD_SECONDS 를 줄여요.`);
  }
}

export function backgroundRanks() {
  const e = ids[Math.floor(Math.random() * ids.length)];
  const q = queues[e.q];
  // 입장 처리된 사람은 ADMITTED(200)로 답해서 에러가 아니에요
  const res = http.get(`${BASE_URL}/${q.queueId}/queue/ranks?identifier=${e.id}`,
    queueParams(q, 'ranks', { tags: { name: 'ranks', phase: phaseNow() }, responseCallback: EXPECT_2XX_OR_400 }));
  const expired = res.status === 400 && (parse(res) || {}).code === 'QUEUE_001';
  if (expired) ranksExpired.add(1);
  ranksUnexpected.add(res.status !== 200 && !expired);
}

export function consume() {
  const size = parseInt(__ENV.SIZE, 10);
  const q = queues[exec.scenario.iterationInTest % seededQueues];
  const res = http.post(`${BASE_URL}/${q.queueId}/queue/consume?size=${size}`, null, queueParams(q, 'consume'));
  const body = parse(res);
  if (res.status === 200 && body && Array.isArray(body.data)) {
    admitted.add(body.data.length);
    if (body.data.length === 0) emptyConsume.add(1);
  }
}

export function handleSummary(data) {
  const m = (k) => data.metrics[k] ? data.metrics[k].values : {};
  const r = (v) => (v === undefined ? '-' : Math.round(v * 10) / 10);
  const rows = PHASES.map((p) => {
    const d = m(`http_req_duration{name:consume,size:${p.size}}`);
    const bg = m(`http_req_duration{name:ranks,phase:size${p.size}}`);
    return {
      size: p.size,
      callsPerSec: p.timeUnit === '5s' ? p.rate / 5 : p.rate,
      consumeP50: d['p(50)'], consumeP95: d['p(95)'], consumeP99: d['p(99)'], consumeMax: d.max,
      admittedUsers: m(`consume_admitted_users{size:${p.size}}`).count || 0,
      emptyCalls: m(`consume_empty{size:${p.size}}`).count || 0,
      bgRanksP95: bg['p(95)'], bgRanksP99: bg['p(99)'], bgRanksMax: bg.max,
    };
  });
  const warm = m('http_req_duration{name:ranks,phase:warmup}');
  const lines = [
    '',
    `[S3 입장] size 별 결과 (배경 순번 조회 ${BG_RATE} req/s)`,
    `기준선(워밍업 중 배경 순번 조회): p95 ${r(warm['p(95)'])} ms, p99 ${r(warm['p(99)'])} ms`,
    'size | 호출/초 | consume p50 | p95 | p99 | max ms | 입장 인원 | 빈 호출 | 배경 ranks p95 | p99 | max ms',
    ...rows.map((x) => [x.size, x.callsPerSec, r(x.consumeP50), r(x.consumeP95), r(x.consumeP99), r(x.consumeMax),
      x.admittedUsers, x.emptyCalls, r(x.bgRanksP95), r(x.bgRanksP99), r(x.bgRanksMax)].join(' | ')),
    `입장 기록 만료로 QUEUE_001: ${m('ranks_admitted_expired').count || 0}건 · 그 밖의 순번 조회 실패율: ${((m('ranks_unexpected_error').rate || 0) * 100).toFixed(3)}%`,
    `dropped_iterations(전체): ${m('dropped_iterations').count || 0}`,
    '',
  ];
  return {
    stdout: lines.join('\n'),
    [resultPath('s3-consume')]: JSON.stringify(Object.assign(resultMeta({ scenario: 'S3', bgRate: BG_RATE, holdSeconds: HOLD_SEC }),
      { baselineRanks: warm, rows, droppedIterations: m('dropped_iterations').count || 0 }), null, 2),
  };
}
