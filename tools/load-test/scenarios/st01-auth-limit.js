// ST-01 auth 판정 한계 (계획 8.3).
// 정적 테스트 앱에 OPTIONS /를 보냅니다. auth는 GET과 같은 판정을 하고, 정적 게이트웨이 nginx는 405로 끝내
// S3까지 가지 않습니다. 그래서 Envoy와 auth만 일합니다. 기대 상태는 405입니다(ST-00에서 확인).
// ST-09(auth 과부하 연쇄)는 HOLD_LAST_SEC로 마지막 단계를 길게 유지해 같은 스크립트로 돌립니다.
import http from 'k6/http';
import { check } from 'k6';
import { appCookieHeader, appUrl, env, guard, listEnv, numberEnv, plan, required, stageAt, stageThresholds, SUMMARY_TREND_STATS, summaryWriter, tlsOptions } from '../lib/common.js';
import { DEFAULTS } from '../lib/defaults.js';

const D = DEFAULTS.st01;

const RATES = listEnv('RATES', D.RATES);
const HOLD = numberEnv('HOLD_SEC', D.HOLD_SEC);
const RAMP = numberEnv('RAMP_SEC', D.RAMP_SEC);
const HOLD_LAST = numberEnv('HOLD_LAST_SEC', D.HOLD_LAST_SEC);
const p = plan(RATES, HOLD, RAMP, 'rps');
if (HOLD_LAST > 0) {
  const last = RATES[RATES.length - 1];
  p.stages.push({ target: last, duration: `${HOLD_LAST}s` });
  p.windows.push({ label: `hold-${last}rps`, from: p.totalSec, to: p.totalSec + HOLD_LAST, target: last });
  p.totalSec += HOLD_LAST;
}
const SCENARIO = env('SCENARIO_ID', 'ST-01');

export const options = {
  ...tlsOptions(),
  discardResponseBodies: true,
  scenarios: {
    auth: {
      executor: 'ramping-arrival-rate',
      startRate: RATES[0],
      timeUnit: '1s',
      preAllocatedVUs: numberEnv('PRE_VUS', D.PRE_VUS),
      maxVUs: numberEnv('MAX_VUS', D.MAX_VUS),
      stages: p.stages,
    },
  },
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: stageThresholds(p.windows, ['http_req_duration', 'http_req_failed']),
};

const HOST = required('APP_HOST');
const COOKIE = appCookieHeader();
// 405는 정상 응답(인증 통과 후 nginx가 OPTIONS를 거절)이므로 실패로 세지 않습니다.
http.setResponseCallback(http.expectedStatuses(405));

export default function () {
  const stage = stageAt(p.windows);
  const res = http.request('OPTIONS', appUrl(HOST, '/'), null, {
    headers: { Cookie: COOKIE },
    tags: { stage, kind: 'auth-check', name: 'OPTIONS /' },
    timeout: '10s',
  });
  guard(res);
  check(res, { '405 (auth 통과)': (r) => r.status === 405 }, { stage });
}

export const handleSummary = summaryWriter(SCENARIO, {
  title: 'auth 판정 한계',
  model: 'ramping-arrival-rate',
  unit: 'rps',
  windows: p.windows,
  totalSec: p.totalSec,
  host: HOST,
});
