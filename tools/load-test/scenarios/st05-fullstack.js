// ST-05 인기 fullstack 대시보드 (계획 8.3). VU마다 10초마다 같은 조회를 반복합니다.
// (a) DataLake 조회 API(DATALAKE_PATH): 결과 캐시 5분이 만료되는 순간의 Athena 중복 실행을 봅니다.
// (b) 앱 DB 조회 API(APPDB_PATH): 앱 DB 연결 1개에서 쿼리가 줄 서는지 봅니다.
// Athena 앱 한도(하루 약 500건) 안에 들도록 기본값을 150 VU, 7분(캐시 만료 1번)으로 둡니다(계획 8.7).
import http from 'k6/http';
import { check, sleep } from 'k6';
import { appCookieHeader, appUrl, env, guard, kindThresholds, numberEnv, required, stageAt, stageThresholds, SUMMARY_TREND_STATS, summaryWriter, tlsOptions } from '../lib/common.js';
import { DEFAULTS } from '../lib/defaults.js';

const D = DEFAULTS.st05;

const USERS = numberEnv('USERS', D.USERS);
const DURATION = numberEnv('DURATION_SEC', D.DURATION_SEC);
const THINK = numberEnv('THINK_SEC', D.THINK_SEC);
const SCENARIO = env('SCENARIO_ID', 'ST-05');
const windows = [{ label: `01-${USERS}vu`, from: 0, to: DURATION, target: USERS }];
const KINDS = ['datalake', 'app-db'];

export const options = {
  ...tlsOptions(),
  scenarios: { users: { executor: 'constant-vus', vus: USERS, duration: `${DURATION}s`, gracefulStop: '70s' } },
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: { ...stageThresholds(windows, ['http_req_duration', 'http_req_failed']), ...kindThresholds(KINDS) },
};

const HOST = required('FULLSTACK_HOST');
const DATALAKE_PATH = env('DATALAKE_PATH', '');
const APPDB_PATH = env('APPDB_PATH', '');
const API = { Accept: 'application/json', 'Sec-Fetch-Dest': 'empty', 'Sec-Fetch-Mode': 'same-origin' };

export default function () {
  const stage = stageAt(windows);
  const headers = { Cookie: appCookieHeader(env('FULLSTACK_COOKIE') ? 'FULLSTACK_COOKIE' : 'APP_COOKIE'), ...API };
  // 사용자마다 시작 시각을 흩어 첫 요청이 한순간에 몰리지 않게 합니다.
  if (__ITER === 0) sleep(Math.random() * THINK);
  if (DATALAKE_PATH) {
    // DataLake는 결과를 최대 1분 기다리므로 제한 시간을 그보다 길게 둡니다.
    const res = http.get(appUrl(HOST, DATALAKE_PATH), { headers, tags: { stage, kind: 'datalake', name: 'datalake query' }, timeout: '75s' });
    guard(res);
    check(res, { 'datalake 200': (r) => r.status === 200 }, { kind: 'datalake' });
  }
  if (APPDB_PATH) {
    const res = http.get(appUrl(HOST, APPDB_PATH), { headers, tags: { stage, kind: 'app-db', name: 'app db query' }, timeout: '30s' });
    guard(res);
    check(res, { 'app-db 200': (r) => r.status === 200 }, { kind: 'app-db' });
  }
  sleep(THINK);
}

export const handleSummary = summaryWriter(SCENARIO, {
  title: '인기 fullstack 대시보드',
  model: 'constant-vus',
  unit: 'vu',
  windows,
  totalSec: DURATION,
  host: HOST,
  kinds: KINDS,
});
