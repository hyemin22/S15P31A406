// ST-02 앱 첫 방문 몰림 (계획 8.3). 반복 1회 = 캐시 없는 첫 방문 1회.
// 새 방문 도착률(초당 방문 수)을 단계적으로 올려 auth와 정적 게이트웨이(서명 사이드카)를 함께 봅니다.
import { env, kindThresholds, listEnv, numberEnv, plan, required, stageAt, stageThresholds, SUMMARY_TREND_STATS, summaryWriter, tlsOptions } from '../lib/common.js';
import { firstVisit, VISIT_KINDS } from '../lib/visit.js';
import { DEFAULTS } from '../lib/defaults.js';

const D = DEFAULTS.st02;

const RATES = listEnv('RATES', D.RATES);
const HOLD = numberEnv('HOLD_SEC', D.HOLD_SEC);
const RAMP = numberEnv('RAMP_SEC', D.RAMP_SEC);
const p = plan(RATES, HOLD, RAMP, 'visit/s');
const SCENARIO = env('SCENARIO_ID', 'ST-02');

export const options = {
  ...tlsOptions(),
  scenarios: {
    visits: {
      executor: 'ramping-arrival-rate',
      startRate: RATES[0],
      timeUnit: '1s',
      preAllocatedVUs: numberEnv('PRE_VUS', D.PRE_VUS),
      maxVUs: numberEnv('MAX_VUS', D.MAX_VUS),
      stages: p.stages,
    },
  },
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: { ...stageThresholds(p.windows, ['http_req_duration', 'http_req_failed', 'iteration_duration']), ...kindThresholds(VISIT_KINDS) },
};

const HOST = required('APP_HOST');

export default function () {
  firstVisit(HOST, { stage: stageAt(p.windows) });
}

export const handleSummary = summaryWriter(SCENARIO, {
  title: '앱 첫 방문 몰림',
  model: 'ramping-arrival-rate',
  unit: 'visit/s',
  windows: p.windows,
  totalSec: p.totalSec,
  host: HOST,
  kinds: VISIT_KINDS,
});
