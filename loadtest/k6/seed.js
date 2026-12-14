// 대기자 미리 채우기: 큐마다 W명을 add 하고 받은 식별자를 /data/ids.json 에 저장해요 (plan.md 4.3).
// S2(순번 조회), S3(입장)가 이 식별자를 무작위로 골라 조회해요.
//
//   docker compose run --rm -e SEED_QUEUES=20 -e SEED_PER_QUEUE=7500 k6 run /scripts/seed.js
//
// 대기자 15만 명을 가상 사용자 15만 개로 흉내 내지 않아요 (VU 하나가 메모리 수 MB).
// setup() 안에서 http.batch 로 여러 요청을 동시에 보내 줄을 세우고, 식별자만 파일로 남겨요.
// 측정이 아니라 준비 단계라서 이 스크립트의 지연은 결과에 쓰지 않아요.
import http from 'k6/http';
import { check, fail } from 'k6';
import { BASE_URL, DATA_DIR, DNS, SYSTEM_TAGS, queueParams, parse, isSuccess } from './lib/config.js';
import { loadQueues } from './lib/queues.js';

const queues = loadQueues();
const SEED_QUEUES = Math.min(parseInt(__ENV.SEED_QUEUES || '20', 10), queues.length);
const PER_QUEUE = parseInt(__ENV.SEED_PER_QUEUE || '7500', 10);
// 동시 요청 수. 200 으로 했더니 배치마다 새 연결을 열어 k6 컨테이너의 임시 포트가 바닥났어요
// ("cannot assign requested address"). Windows Docker Desktop 에서는 20 도 바닥나서
// 기본값을 2 로 낮췄어요. 15만 명에 약 2분이에요 (2026-12-13 실측).
const CONCURRENCY = parseInt(__ENV.SEED_CONCURRENCY || '2', 10);
const OUT = __ENV.IDS_FILE || 'ids.json';

export const options = {
  scenarios: { seed: { executor: 'shared-iterations', vus: 1, iterations: 1 } },
  setupTimeout: '30m',
  batchPerHost: 0,
  dns: DNS, // http.batch 의 호스트당 동시 요청 수 제한(기본 6)을 풀어요
  systemTags: SYSTEM_TAGS,
  thresholds: { checks: ['rate==1'] },
};

export function setup() {
  const started = Date.now();
  const entries = [];
  for (let qi = 0; qi < SEED_QUEUES; qi++) {
    const q = queues[qi];
    if (PER_QUEUE > q.maxWaiting) {
      fail(`큐 ${q.queueId} 의 상한(${q.maxWaiting})보다 많이 넣으려 해요. SEED_PER_QUEUE 를 줄이거나 bootstrap 의 MAX_WAITING 을 올려요.`);
    }
    let done = 0;
    while (done < PER_QUEUE) {
      const n = Math.min(CONCURRENCY, PER_QUEUE - done);
      const reqs = [];
      for (let k = 0; k < n; k++) {
        reqs.push(['POST', `${BASE_URL}/${q.queueId}/queue/add`, null, queueParams(q, 'seed_add')]);
      }
      const responses = http.batch(reqs);
      for (const r of responses) {
        const body = parse(r);
        if (!check(r, { 'seed add 200': (res) => res.status === 200 && isSuccess(body) })) {
          fail(`큐 ${q.queueId} 채우기 실패: ${r.status} ${r.body}`);
        }
        entries.push({ q: qi, id: body.data });
      }
      done += n;
    }
    console.log(`[seed] 큐 ${q.queueId}: ${PER_QUEUE}명 (${qi + 1}/${SEED_QUEUES})`);
  }
  return {
    createdAt: new Date().toISOString(),
    seconds: Math.round((Date.now() - started) / 1000),
    queues: SEED_QUEUES,
    perQueue: PER_QUEUE,
    entries,
  };
}

export default function () {
  // 준비는 setup() 에서 끝나요.
}

export function handleSummary(data) {
  const s = data.setup_data;
  if (!s || !s.entries) {
    return { stdout: '\n[seed] 실패: 위 로그를 봐요.\n' };
  }
  return {
    [`${DATA_DIR}/${OUT}`]: JSON.stringify(s),
    stdout: `\n[seed] 큐 ${s.queues}개 × ${s.perQueue}명 = ${s.entries.length}명, ${s.seconds}초 → ${DATA_DIR}/${OUT}\n`,
  };
}
