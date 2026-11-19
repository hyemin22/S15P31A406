// ST-07 포털 상시 바닥 부하 (계획 8.3). 포털 탭 USERS개가 30초마다 알림 수를 조회합니다(3,000개면 초당 약 100건).
// 토큰이 5분이면 만료되므로 한 번 실행을 4분 이내로 두고, 필요하면 run.sh로 여러 번 돌립니다.
import { sleep } from 'k6';
import { env, kindThresholds, numberEnv, SUMMARY_TREND_STATS, summaryWriter, tlsOptions } from '../lib/common.js';
import { unreadNotifications } from '../lib/portal.js';
import { DEFAULTS, PORTAL_TOKEN_MAX_SEC } from '../lib/defaults.js';

const D = DEFAULTS.st07;

const USERS = numberEnv('USERS', D.USERS);
const DURATION = numberEnv('DURATION_SEC', D.DURATION_SEC);
const RAMP = numberEnv('RAMP_SEC', D.RAMP_SEC);
const PERIOD = numberEnv('PERIOD_SEC', D.PERIOD_SEC);
if (RAMP + DURATION > PORTAL_TOKEN_MAX_SEC) throw new Error('포털 토큰이 5분이면 만료되므로 RAMP_SEC + DURATION_SEC는 240 이하로 둡니다.');
const SCENARIO = env('SCENARIO_ID', 'ST-07');
const label = `01-${USERS}tabs`;

export const options = {
  ...tlsOptions(),
  scenarios: {
    tabs: {
      executor: 'ramping-vus',
      startVUs: 0,
      stages: [
        { target: USERS, duration: `${RAMP}s` },
        { target: USERS, duration: `${DURATION}s` },
      ],
      gracefulRampDown: '5s',
      gracefulStop: '5s',
    },
  },
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: kindThresholds(['notifications']),
};

export default function () {
  // 탭마다 조회 시각이 흩어지도록 첫 반복만 무작위로 쉽니다.
  if (__ITER === 0) sleep(Math.random() * PERIOD);
  unreadNotifications({ stage: label });
  sleep(PERIOD);
}

export const handleSummary = summaryWriter(SCENARIO, {
  title: '포털 상시 바닥 부하',
  model: 'ramping-vus',
  unit: 'tab',
  windows: [
    { label: 'ramp', from: 0, to: RAMP, target: USERS },
    { label, from: RAMP, to: RAMP + DURATION, target: USERS },
  ],
  totalSec: RAMP + DURATION,
  kinds: ['notifications'],
});
