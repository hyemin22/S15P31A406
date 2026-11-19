// ST-06 앱 스토어 첫 화면 몰림 (계획 8.3). 반복 1회 = 앱 스토어 첫 화면 1번(목록 1건 + 썸네일).
// 기본: 1,000명이 10분에 걸쳐(초당 1.7명) → 1분 안에(초당 17명). 토큰이 5분이면 만료되므로 단계마다 따로 실행합니다.
// 예: RATE=1.7 DURATION_SEC=230, 다음 실행 RATE=17 DURATION_SEC=60 (run.sh가 단계마다 새 토큰을 받습니다).
import { env, kindThresholds, numberEnv, SUMMARY_TREND_STATS, summaryWriter, tlsOptions } from '../lib/common.js';
import { openAppStore, STORE_KINDS } from '../lib/portal.js';
import { DEFAULTS, PORTAL_TOKEN_MAX_SEC } from '../lib/defaults.js';

const D = DEFAULTS.st06;

const RATE = numberEnv('RATE', D.RATE);
const DURATION = numberEnv('DURATION_SEC', D.DURATION_SEC);
if (DURATION > PORTAL_TOKEN_MAX_SEC) throw new Error('포털 토큰이 5분이면 만료되므로 DURATION_SEC는 240 이하로 둡니다.');
const SCENARIO = env('SCENARIO_ID', 'ST-06');
// 초당 소수 도착률은 timeUnit을 늘려 정수로 맞춥니다(1.7/s = 17/10s).
const PER_10S = Math.round(RATE * 10);
const label = `01-${RATE}open/s`;

export const options = {
  ...tlsOptions(),
  scenarios: {
    store: {
      executor: 'constant-arrival-rate',
      rate: PER_10S,
      timeUnit: '10s',
      duration: `${DURATION}s`,
      preAllocatedVUs: numberEnv('PRE_VUS', D.PRE_VUS),
      maxVUs: numberEnv('MAX_VUS', D.MAX_VUS),
    },
  },
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: kindThresholds(STORE_KINDS),
};

export default function () {
  openAppStore({ stage: label });
}

export const handleSummary = summaryWriter(SCENARIO, {
  title: '앱 스토어 첫 화면 몰림',
  model: 'constant-arrival-rate',
  unit: 'open/s',
  windows: [{ label, from: 0, to: DURATION, target: RATE }],
  totalSec: DURATION,
  kinds: STORE_KINDS,
});
