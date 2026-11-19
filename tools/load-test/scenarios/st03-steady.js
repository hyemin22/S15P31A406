// ST-03 평상시 사용 (load / stress, 계획 8.3). VU 1명 = 앱을 계속 쓰는 사용자 1명.
// 반복 1회: 재방문(머리말 + 세션 + index.html 304) 뒤 10초마다 주기 요청을 POLLS번. 사용자 1명당 auth 판정 약 0.3건/초.
// 첫 방문 몰림은 ST-02가 따로 보므로, 파일 경로·ETag는 setup에서 한 번만 받아 모든 VU가 나눠 씁니다.
import { sleep } from 'k6';
import { env, kindThresholds, listEnv, numberEnv, plan, required, stageAt, stageThresholds, SUMMARY_TREND_STATS, summaryWriter, tlsOptions } from '../lib/common.js';
import { firstVisit, poll, revisit, REVISIT_KINDS } from '../lib/visit.js';
import { DEFAULTS } from '../lib/defaults.js';

const D = DEFAULTS.st03;

const USERS = listEnv('USERS', D.USERS);
const HOLD = numberEnv('HOLD_SEC', D.HOLD_SEC);
const RAMP = numberEnv('RAMP_SEC', D.RAMP_SEC);
const POLLS = numberEnv('POLLS', D.POLLS);
const THINK = numberEnv('THINK_SEC', D.THINK_SEC);
const p = plan(USERS, HOLD, RAMP, 'vu');
const SCENARIO = env('SCENARIO_ID', 'ST-03');

export const options = {
  ...tlsOptions(),
  scenarios: {
    users: { executor: 'ramping-vus', startVUs: 0, stages: p.stages, gracefulRampDown: '10s', gracefulStop: '10s' },
  },
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: { ...stageThresholds(p.windows, ['http_req_duration', 'http_req_failed']), ...kindThresholds(REVISIT_KINDS) },
};

const HOST = required('APP_HOST');

export function setup() {
  return firstVisit(HOST, { stage: 'setup' });
}

export default function (state) {
  revisit(HOST, state, { stage: stageAt(p.windows) });
  for (let i = 0; i < POLLS; i++) {
    // 사용자마다 쉬는 시간을 조금씩 흩어 요청이 같은 순간에 몰리지 않게 합니다.
    sleep(THINK * (0.8 + Math.random() * 0.4));
    poll(HOST, state, { stage: stageAt(p.windows) });
  }
}

export const handleSummary = summaryWriter(SCENARIO, {
  title: '평상시 사용 (load / stress)',
  model: 'ramping-vus',
  unit: 'vu',
  windows: p.windows,
  totalSec: p.totalSec,
  host: HOST,
  kinds: REVISIT_KINDS,
});
