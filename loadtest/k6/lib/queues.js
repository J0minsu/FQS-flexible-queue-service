// bootstrap.js 가 만든 큐 목록을 읽어요.
// SharedArray 는 init 단계에서 한 번만 읽고 모든 가상 사용자(VU)가 같은 메모리를 봐요.
// 그냥 JSON.parse(open()) 하면 VU 마다 복사본이 생겨서 수천 VU 면 메모리가 크게 늘어요.
import { SharedArray } from 'k6/data';
import { DATA_DIR } from './config.js';

export function loadQueues(file = __ENV.QUEUES_FILE || 'queues.json') {
  return new SharedArray(`queues:${file}`, () => {
    let raw;
    try {
      raw = open(`${DATA_DIR}/${file}`);
    } catch (e) {
      throw new Error(`${DATA_DIR}/${file} 이 없어요. 먼저 bootstrap.js 를 실행해요 (loadtest/README.md).`);
    }
    const queues = JSON.parse(raw).queues;
    if (!queues || queues.length === 0) {
      throw new Error(`${file} 에 큐가 없어요. bootstrap.js 를 다시 실행해요.`);
    }
    return queues;
  });
}

// seed.js 가 만든 대기자 식별자 [{ q: 큐 순번, id }]. 수십만 개라 반드시 SharedArray 로 읽어요.
export function loadIds(file = __ENV.IDS_FILE || 'ids.json') {
  return new SharedArray(`ids:${file}`, () => {
    let raw;
    try {
      raw = open(`${DATA_DIR}/${file}`);
    } catch (e) {
      throw new Error(`${DATA_DIR}/${file} 이 없어요. 먼저 seed.js 를 실행해요 (loadtest/README.md).`);
    }
    return JSON.parse(raw).entries;
  });
}
