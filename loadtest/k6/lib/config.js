// 모든 k6 스크립트가 같이 쓰는 설정 (docs/loadtest/plan.md 4.3, 7.1).
import http from 'k6/http';

// k6 는 compose 네트워크 안에서 게이트웨이로 쏴요. Windows 에서 localhost 로 쏘면 WSL2 네트워크 변환 비용이 섞여요.
// 가입, 로그인, 큐 생성(bootstrap)은 항상 게이트웨이로 보내요.
export const GATEWAY_URL = __ENV.GATEWAY_URL || 'http://gateway:19091';

// 진단용 (plan.md 4.2): TARGET=direct 면 게이트웨이를 건너뛰고 큐 서버(queue:19096)를 직접 불러요.
// 게이트웨이 경유 결과와의 차이가 "게이트웨이 + secret 조회"의 비용이에요. 대표 숫자에는 쓰지 않아요.
// 직접 호출이라 X-Tenant-Id 가 없어서 이벤트의 tenantId 는 비어 있어요 (측정에는 영향 없음).
export const TARGET = __ENV.TARGET === 'direct' ? 'direct' : 'gateway';
export const BASE_URL = __ENV.BASE_URL || (TARGET === 'direct' ? 'http://queue:19096' : GATEWAY_URL);

// 큐 서버가 여러 대면 Docker DNS 가 IP 를 여러 개 돌려줘요. 직접 호출 때 고르게 나뉘도록 돌아가며 골라요.
export const DNS = { ttl: '1m', select: 'roundRobin', policy: 'preferIPv4' };
export const PROMETHEUS_URL = __ENV.PROMETHEUS_URL || 'http://prometheus:9090';
export const DATA_DIR = __ENV.DATA_DIR || '/data';

// k6 가 붙이는 기본 태그 중 url 은 뺐어요. ranks 는 ?identifier= 가 요청마다 달라서
// url 태그를 그대로 두면 Prometheus 시계열이 요청 수만큼 생겨요 (카디널리티 폭발).
// 대신 요청마다 name 태그(add, ranks, consume)를 붙여서 API 별로 봐요.
export const SYSTEM_TAGS = [
  'status', 'method', 'name', 'group', 'check', 'error', 'error_code',
  'scenario', 'expected_response',
];

// SLO 출발값 [가정]. 기준선 측정 뒤 고치면 plan.md 7.1 에도 기록해요.
export const SLO = {
  addRanksP95: 100,
  addRanksP99: 300,
  consumeP95: 200,
  errorRate: 0.001,
};

// 용량 시나리오 공통 합격 기준. 이 중 하나라도 깨지면 k6 가 0 이 아닌 종료 코드(99)로 끝나요.
export function capacityThresholds(names) {
  const t = {
    http_req_failed: [`rate<${SLO.errorRate}`],
    dropped_iterations: ['count==0'],
  };
  for (const n of names) {
    const p95 = n === 'consume' ? SLO.consumeP95 : SLO.addRanksP95;
    t[`http_req_duration{name:${n}}`] = [`p(95)<${p95}`];
    if (n !== 'consume') t[`http_req_duration{name:${n}}`].push(`p(99)<${SLO.addRanksP99}`);
  }
  return t;
}

// 큐 상한에 걸린 429(QUEUE_006) 는 설계대로의 거절이라 에러율에 넣지 않아요.
// 대신 status 태그로 따로 세요 (http_reqs{status="429"}).
export const EXPECT_2XX_OR_429 = http.expectedStatuses({ min: 200, max: 299 }, 429);

export function queueParams(queue, name, extra = {}) {
  return Object.assign({
    headers: { 'X-Secret-Key': queue.secretKey },
    tags: { name },
  }, extra);
}

// FQS 공통 응답 { success: "true"|"false", code, data|msg }
export function parse(res) {
  try {
    return res.json();
  } catch (e) {
    return null;
  }
}

export function isSuccess(body) {
  return body !== null && (body.success === 'true' || body.success === true);
}
