// 계단식 도착률(ramping-arrival-rate)과 단계별 SLO 판정 (plan.md 4.2, 7.2).
//
// 왜 단계별로 보나요
//   k6 thresholds 는 기본적으로 "실행 전체"를 한 번에 봐요. 500 → 5,000 req/s 로 올리는 실행에서
//   전체 p95 를 보면 낮은 단계가 높은 단계의 지연을 가려 버려요. 그래서 요청마다 stage 태그를 붙이고
//   단계마다 따로 thresholds 를 걸어요. 어느 단계가 SLO 를 처음 깨는지가 곧 한계예요.
//
// 모양
//   [워밍업 1분] → [올리기 10초 → 유지 2분] × 단계 수
//   워밍업과 올리기 구간은 stage 태그가 'warmup', 'ramp' 라서 판정에서 빠져요 (JIT 가 덜 된 구간, 과도 구간).
//
// "지속 가능 최대 처리량" = SLO 를 전부 지키면서 유지 구간을 끝까지 버틴 가장 높은 단계의 도착률.
import exec from 'k6/execution';
import { SLO, TARGET } from './config.js';

function parseDuration(s) {
  const m = /^(\d+)(ms|s|m)$/.exec(s);
  if (!m) throw new Error(`기간 형식이 이상해요: ${s} (예: 10s, 2m)`);
  const n = parseInt(m[1], 10);
  return m[2] === 'ms' ? n : m[2] === 's' ? n * 1000 : n * 60000;
}

/**
 * @param {object} o
 * @param {number} o.start  첫 단계 도착률 (req/s)
 * @param {number} o.step   단계마다 더할 값
 * @param {number} o.steps  단계 수
 * @param {string} o.hold   단계 유지 시간 (기본 2m)
 * @param {string} o.ramp   단계 사이 올리는 시간 (기본 10s)
 * @param {string} o.warmup 워밍업 시간 (기본 1m, 첫 단계 도착률로)
 */
export function steppedPlan(o) {
  const hold = o.hold || '2m';
  const ramp = o.ramp || '10s';
  const warmup = o.warmup || '1m';
  const holdMs = parseDuration(hold);
  const rampMs = parseDuration(ramp);
  const warmupMs = parseDuration(warmup);

  const rates = [];
  for (let i = 0; i < o.steps; i++) rates.push(o.start + o.step * i);

  const stages = [{ duration: rampMs > 0 ? ramp : '1s', target: rates[0] }, { duration: warmup, target: rates[0] }];
  for (const r of rates) {
    stages.push({ duration: ramp, target: r });
    stages.push({ duration: hold, target: r });
  }

  // 시작 시각 기준 경과 시간으로 지금이 어느 구간인지 계산해요.
  const firstRampMs = rampMs > 0 ? rampMs : 1000;
  function stageNow() {
    const elapsed = Date.now() - exec.scenario.startTime;
    let t = elapsed - firstRampMs;
    if (t < 0) return 'ramp';
    if (t < warmupMs) return 'warmup';
    t -= warmupMs;
    const i = Math.floor(t / (rampMs + holdMs));
    if (i >= rates.length) return 'ramp'; // 끝난 뒤 남은 요청 (graceful stop)
    return (t - i * (rampMs + holdMs)) < rampMs ? 'ramp' : String(i);
  }

  return {
    rates,
    stages,
    stageNow,
    totalSeconds: (firstRampMs + warmupMs + rates.length * (rampMs + holdMs)) / 1000,
    holdSeconds: holdMs / 1000,
  };
}

/**
 * 단계마다 SLO thresholds 를 만들어요. 한 단계라도 깨지면 30초 뒤(표본이 쌓이게) 실행을 멈춰요.
 * 멈추면 종료 코드 99 예요. "SLO 가 깨질 때까지 올린다"가 목적이라, 마지막 단계에서 멈추는 건 정상이에요.
 * http_reqs 의 count>=0 은 판정용이 아니라 단계별 요청 수를 요약에 남기려고 걸어요.
 */
export function stageThresholds(plan, name, { p95 = SLO.addRanksP95, p99 = SLO.addRanksP99, abort = true } = {}) {
  const t = {};
  const opt = (expr) => (abort ? { threshold: expr, abortOnFail: true, delayAbortEval: '30s' } : expr);
  plan.rates.forEach((_, i) => {
    const durationRules = [opt(`p(95)<${p95}`)];
    if (p99) durationRules.push(opt(`p(99)<${p99}`));
    t[`http_req_duration{name:${name},stage:${i}}`] = durationRules;
    t[`http_req_failed{name:${name},stage:${i}}`] = [opt(`rate<${SLO.errorRate}`)];
    t[`http_reqs{name:${name},stage:${i}}`] = ['count>=0'];
  });
  return t;
}

/**
 * 단계별 결과 표. 실제로 보낸 요청 수 / (목표 도착률 × 유지 시간) 이 99% 미만이면
 * k6 가 목표를 못 맞춘 구간(dropped_iterations)이라 그 단계는 무효로 표시해요.
 */
export function stageReport(data, plan, name, title) {
  const rows = [];
  let sustained = null;
  plan.rates.forEach((rate, i) => {
    const d = data.metrics[`http_req_duration{name:${name},stage:${i}}`];
    const f = data.metrics[`http_req_failed{name:${name},stage:${i}}`];
    const c = data.metrics[`http_reqs{name:${name},stage:${i}}`];
    if (!d || !c || !c.values.count) {
      rows.push({ stage: i, target: rate, ran: false });
      return;
    }
    const achieved = c.values.count / plan.holdSeconds;
    const sloOk = Object.values(d.thresholds || {}).every((t) => t.ok)
      && Object.values((f && f.thresholds) || {}).every((t) => t.ok);
    const generatorOk = achieved >= rate * 0.99;
    // 유지 구간을 끝까지 돌았는지: 중간에 멈춘 단계는 요청 수가 모자라서 generatorOk 가 거짓이 돼요.
    const row = {
      stage: i,
      target: rate,
      achieved: Math.round(achieved),
      p50: round(d.values['p(50)']),
      p95: round(d.values['p(95)']),
      p99: round(d.values['p(99)']),
      max: round(d.values.max),
      errorRate: f ? f.values.rate : 0,
      sloOk,
      generatorOk,
      ran: true,
    };
    rows.push(row);
    if (sloOk && generatorOk && (sustained === null || rate > sustained)) sustained = rate;
  });

  const lines = [
    '',
    `[${title}] 단계별 결과 (유지 구간만, 워밍업과 올리기 구간 제외)`,
    '단계 | 목표 req/s | 실제 req/s | p50 ms | p95 ms | p99 ms | max ms | 에러율 | SLO | 발생기',
  ];
  for (const r of rows) {
    if (!r.ran) {
      lines.push(`${r.stage} | ${r.target} | - | 실행 안 됨 (앞 단계에서 멈춤)`);
      continue;
    }
    lines.push([r.stage, r.target, r.achieved, r.p50, r.p95, r.p99, r.max,
      `${(r.errorRate * 100).toFixed(3)}%`, r.sloOk ? '통과' : '위반',
      r.generatorOk ? '정상' : '목표 미달 또는 중단(무효)'].join(' | '));
  }
  lines.push(sustained === null
    ? '지속 가능 최대 처리량: 없음 (첫 단계부터 SLO 위반 또는 발생기 부족)'
    : `지속 가능 최대 처리량: ${sustained} req/s`);
  lines.push('');
  return { rows, sustained, text: lines.join('\n') };
}

function round(v) {
  return v === undefined ? null : Math.round(v * 10) / 10;
}

/** 결과 JSON 파일 이름. /results 는 docs/loadtest/results 에 마운트돼요. */
export function resultPath(scenario) {
  const ts = new Date().toISOString().replace(/[:.]/g, '-');
  const servers = __ENV.QUEUE_SERVERS || 'unknown';
  const via = TARGET === 'direct' ? '-direct' : '';
  return `/results/${scenario}${via}-q${servers}-${ts}.json`;
}

export function resultMeta(extra = {}) {
  return Object.assign({
    fqsTag: __ENV.FQS_TAG || 'unknown',
    queueServers: __ENV.QUEUE_SERVERS || 'unknown',
    target: TARGET,
    environment: __ENV.LT_ENV || 'local',
    finishedAt: new Date().toISOString(),
  }, extra);
}
