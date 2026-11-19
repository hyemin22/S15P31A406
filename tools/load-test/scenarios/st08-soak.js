// ST-08 지속 (soak, 계획 8.3). ST-03의 재방문 구성을 USERS명이 DURATION 동안 계속합니다.
// 메모리 추세와 연결 수를 보려고 부하를 일정하게 둡니다. 포털 알림 조회(ST-07)는 토큰이 5분이면 만료되므로
// 같은 시간에 run.sh로 st07을 4분씩 이어 붙여 함께 돌립니다(README 「ST-08」).
import { sleep } from 'k6';
import { env, kindThresholds, numberEnv, required, stageAt, stageThresholds, SUMMARY_TREND_STATS, summaryWriter, tlsOptions } from '../lib/common.js';
import { firstVisit, poll, revisit, REVISIT_KINDS } from '../lib/visit.js';
import { DEFAULTS } from '../lib/defaults.js';

const D = DEFAULTS.st08;

const USERS = numberEnv('USERS', D.USERS);
const DURATION = numberEnv('DURATION_SEC', D.DURATION_SEC);
const RAMP = numberEnv('RAMP_SEC', D.RAMP_SEC);
const POLLS = numberEnv('POLLS', D.POLLS);
const THINK = numberEnv('THINK_SEC', D.THINK_SEC);
const SCENARIO = env('SCENARIO_ID', 'ST-08');
// 10분마다 구간을 나눠 처음과 끝의 응답 시간을 비교합니다.
const SLICE = numberEnv('SLICE_SEC', D.SLICE_SEC);
const windows = [{ label: 'ramp', from: 0, to: RAMP, target: USERS }];
for (let t = 0; t < DURATION; t += SLICE) {
  windows.push({ label: `${String(windows.length).padStart(2, '0')}-${Math.round(t / 60)}m`, from: RAMP + t, to: RAMP + Math.min(t + SLICE, DURATION), target: USERS });
}

export const options = {
  ...tlsOptions(),
  scenarios: {
    users: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { target: USERS, duration: `${RAMP}s` },
        { target: USERS, duration: `${DURATION}s` },
      ],
      gracefulRampDown: '10s',
      gracefulStop: '10s',
    },
  },
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: { ...stageThresholds(windows, ['http_req_duration', 'http_req_failed']), ...kindThresholds(REVISIT_KINDS) },
};

const HOST = required('APP_HOST');

export function setup() {
  return firstVisit(HOST, { stage: 'setup' });
}

export default function (state) {
  revisit(HOST, state, { stage: stageAt(windows) });
  for (let i = 0; i < POLLS; i++) {
    sleep(THINK * (0.8 + Math.random() * 0.4));
    poll(HOST, state, { stage: stageAt(windows) });
  }
}

export const handleSummary = summaryWriter(SCENARIO, {
  title: '지속 (soak)',
  model: 'ramping-vus',
  unit: 'vu',
  windows,
  totalSec: RAMP + DURATION,
  host: HOST,
  kinds: REVISIT_KINDS,
});
