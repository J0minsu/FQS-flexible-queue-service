// S2 순번 조회 한계: ranks 가 초당 몇 건까지 버티나. 정책 목표 17,600 req/s 를 넘나 (plan.md 4.1, 4.2).
//
//   준비: bootstrap (큐 20개) → seed (큐마다 7,500명 = 15만 명)
//   docker compose run --rm -e QUEUE_SERVERS=1 k6 run -o experimental-prometheus-rw /scripts/s2-ranks.js
//
// seed 가 만든 식별자를 무작위로 골라 조회해요 (상태 없는 요청을 도착률로).
// 이 시나리오에서는 입장(consume)을 돌리지 않아서 응답이 전부 WAITING 이어야 해요. 1% 표본으로 확인해요.
// 기본: 워밍업 1분(2,000/s) → 2,000, 4,000, ... 20,000 req/s 를 2분씩. SLO 가 깨지면 30초 뒤 멈춰요.
import http from 'k6/http';
import { check } from 'k6';
import { BASE_URL, DNS, SYSTEM_TAGS, queueParams, parse } from './lib/config.js';
import { loadQueues, loadIds } from './lib/queues.js';
import { steppedPlan, stageThresholds, stageReport, resultPath, resultMeta } from './lib/steps.js';

const queues = loadQueues();
const ids = loadIds();
const SAMPLE = parseFloat(__ENV.SAMPLE_RATE || '0.01');
const plan = steppedPlan({
  start: parseInt(__ENV.S2_START || '2000', 10),
  step: parseInt(__ENV.S2_STEP || '2000', 10),
  steps: parseInt(__ENV.S2_STEPS || '10', 10),
  hold: __ENV.STEP_HOLD,
  ramp: __ENV.STEP_RAMP,
  warmup: __ENV.WARMUP,
});

export const options = {
  scenarios: {
    ranks: {
      executor: 'ramping-arrival-rate',
      startRate: 1,
      timeUnit: '1s',
      preAllocatedVUs: parseInt(__ENV.PRE_VUS || '500', 10),
      maxVUs: parseInt(__ENV.MAX_VUS || '5000', 10),
      stages: plan.stages,
    },
  },
  systemTags: SYSTEM_TAGS,
  dns: DNS,
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  thresholds: Object.assign(stageThresholds(plan, 'ranks'), {
    // 표본 검사. WAITING 이 아니면 seed 이후 누가 입장시켰거나 데이터가 섞인 거예요 (초기화 필요)
    'checks{check:ranks_waiting_sample}': ['rate==1'],
  }),
};

export function setup() {
  console.log(`[S2] 단계: ${plan.rates.join(', ')} req/s, 약 ${Math.round(plan.totalSeconds / 60)}분, 대기자 ${ids.length}명 (큐 ${queues.length}개 중 seed 된 큐만)`);
}

export default function () {
  const e = ids[Math.floor(Math.random() * ids.length)];
  const q = queues[e.q];
  const res = http.get(`${BASE_URL}/${q.queueId}/queue/ranks?identifier=${e.id}`,
    queueParams(q, 'ranks', { tags: { name: 'ranks', stage: plan.stageNow() } }));
  if (Math.random() < SAMPLE && res.status === 200) {
    const body = parse(res);
    check(body, { 'ranks_waiting_sample': (b) => b && b.data && b.data.status === 'WAITING' });
  }
}

export function handleSummary(data) {
  const report = stageReport(data, plan, 'ranks', 'S2 순번 조회');
  const extra = {
    droppedIterations: data.metrics.dropped_iterations ? data.metrics.dropped_iterations.values.count : 0,
    maxVUs: data.metrics.vus_max ? data.metrics.vus_max.values.max : null,
    policyTarget: 17600,
  };
  const verdict = report.sustained !== null && report.sustained >= extra.policyTarget
    ? '정책 목표(17,600 req/s) 통과' : '정책 목표(17,600 req/s) 미달 또는 미측정';
  const tail = `dropped_iterations(전체): ${extra.droppedIterations} · 최대 VU: ${extra.maxVUs} · ${verdict}\n`;
  return {
    stdout: report.text + tail,
    [resultPath('s2-ranks')]: JSON.stringify(Object.assign(resultMeta({ scenario: 'S2', rates: plan.rates }), report, extra, { text: undefined }), null, 2),
  };
}
