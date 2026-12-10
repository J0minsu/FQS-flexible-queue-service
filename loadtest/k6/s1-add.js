// S1 진입 한계: add 가 초당 몇 건까지 SLO 를 지키나 (plan.md 4.2).
//
//   docker compose run --rm -e QUEUE_SERVERS=1 k6 run -o experimental-prometheus-rw /scripts/s1-add.js
//
// 열린 모델(ramping-arrival-rate): 서버가 느려져도 도착률은 그대로라, 지연이 실제 사용자 체감에 가까워요.
// 기본: 워밍업 1분(500/s) → 500, 1000, ... 4000 req/s 를 2분씩. 어느 단계든 SLO 가 깨지면 30초 뒤 멈춰요.
// 큐 상한(429, QUEUE_006)이 한계를 가리지 않도록 여러 큐에 돌아가며 넣어요.
// 큐 용량 합이 모자라면 setup 이 미리 알려 줘요 → bootstrap 을 QUEUE_COUNT 를 늘려 다시 돌려요.
import http from 'k6/http';
import { fail } from 'k6';
import exec from 'k6/execution';
import { Rate } from 'k6/metrics';
import { BASE_URL, DNS, SYSTEM_TAGS, EXPECT_2XX_OR_429, queueParams } from './lib/config.js';
import { loadQueues } from './lib/queues.js';
import { steppedPlan, stageThresholds, stageReport, resultPath, resultMeta } from './lib/steps.js';

const queues = loadQueues();
const plan = steppedPlan({
  start: parseInt(__ENV.S1_START || '500', 10),
  step: parseInt(__ENV.S1_STEP || '500', 10),
  steps: parseInt(__ENV.S1_STEPS || '8', 10),
  hold: __ENV.STEP_HOLD,
  ramp: __ENV.STEP_RAMP,
  warmup: __ENV.WARMUP,
});

// 429 는 에러율에서 빼고(EXPECT_2XX_OR_429), 이 지표로 따로 세요. 1% 를 넘으면 큐가 모자란 실행이라 무효예요.
const queueFull = new Rate('add_queue_full');
http.setResponseCallback(EXPECT_2XX_OR_429);

export const options = {
  scenarios: {
    add: {
      executor: 'ramping-arrival-rate',
      startRate: 1,
      timeUnit: '1s',
      preAllocatedVUs: parseInt(__ENV.PRE_VUS || '200', 10),
      maxVUs: parseInt(__ENV.MAX_VUS || '3000', 10),
      stages: plan.stages,
    },
  },
  systemTags: SYSTEM_TAGS,
  dns: DNS,
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  thresholds: Object.assign(stageThresholds(plan, 'add'), {
    add_queue_full: ['rate<0.01'],
  }),
};

export function setup() {
  // 계획된 진입 수 (올리기 구간은 평균값으로 근사) vs 큐 용량 합
  let planned = 0;
  let prev = 0;
  for (const s of plan.stages) {
    const sec = parseInt(s.duration, 10) * (s.duration.endsWith('m') ? 60 : 1);
    planned += ((prev + s.target) / 2) * sec;
    prev = s.target;
  }
  const capacity = queues.reduce((sum, q) => sum + q.maxWaiting, 0);
  console.log(`[S1] 단계: ${plan.rates.join(', ')} req/s, 약 ${Math.round(plan.totalSeconds / 60)}분, 계획 진입 약 ${Math.round(planned)}명, 큐 ${queues.length}개 용량 ${capacity}명`);
  if (planned > capacity) {
    fail(`큐 용량(${capacity})이 계획 진입 수(${Math.round(planned)})보다 작아요. 초기화 후 bootstrap 을 -e QUEUE_COUNT=${Math.ceil(planned / 30000) + 5} 로 다시 돌려요.`);
  }
}

export default function () {
  const q = queues[exec.scenario.iterationInTest % queues.length];
  const res = http.post(`${BASE_URL}/${q.queueId}/queue/add`, null,
    queueParams(q, 'add', { tags: { name: 'add', stage: plan.stageNow() } }));
  queueFull.add(res.status === 429);
}

export function handleSummary(data) {
  const report = stageReport(data, plan, 'add', 'S1 진입');
  const extra = {
    droppedIterations: metric(data, 'dropped_iterations', 'count'),
    queueFullRate: metric(data, 'add_queue_full', 'rate'),
    maxVUs: metric(data, 'vus_max', 'max'),
  };
  const tail = `dropped_iterations(전체): ${extra.droppedIterations} · 429 비율: ${((extra.queueFullRate || 0) * 100).toFixed(2)}% · 최대 VU: ${extra.maxVUs}\n`;
  return {
    stdout: report.text + tail,
    [resultPath('s1-add')]: JSON.stringify(Object.assign(resultMeta({ scenario: 'S1', rates: plan.rates }), report, extra, { text: undefined }), null, 2),
  };
}

function metric(data, name, key) {
  return data.metrics[name] ? data.metrics[name].values[key] : null;
}
