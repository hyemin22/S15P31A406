// ST-00 스모크 (계획 8.3). 다른 시나리오의 요청을 각 1회 보내 인증·경로·상태 코드를 확인합니다.
// 값이 없는 환경 변수의 요청은 건너뛰고, 무엇을 확인했는지 meta.json의 checks에 남깁니다.
import http from 'k6/http';
import { check } from 'k6';
import { appCookieHeader, appUrl, env, SUMMARY_TREND_STATS, summaryWriter, tlsOptions } from '../lib/common.js';
import { firstVisit, poll, revisit } from '../lib/visit.js';
import { openAppStore, unreadNotifications } from '../lib/portal.js';

export const options = {
  ...tlsOptions(),
  scenarios: { smoke: { executor: 'per-vu-iterations', vus: 1, iterations: 1, maxDuration: '2m' } },
  summaryTrendStats: SUMMARY_TREND_STATS,
};

const APP_HOST = env('APP_HOST');
const FULLSTACK_HOST = env('FULLSTACK_HOST');
const PORTAL = env('PORTAL_ORIGIN') && env('PORTAL_TOKEN');
http.setResponseCallback(http.expectedStatuses({ min: 200, max: 399 }, 405));

export default function () {
  const tags = { stage: '01-smoke' };
  if (APP_HOST) {
    const res = http.request('OPTIONS', appUrl(APP_HOST, '/'), null, { headers: { Cookie: appCookieHeader() }, tags: { ...tags, kind: 'auth-check', name: 'OPTIONS /' } });
    check(res, { 'ST-01 OPTIONS / → 405': (r) => r.status === 405 });
    // 쿠키 없이 보내면 auth가 거절해야 합니다(인증을 실제로 거치는지 확인).
    const anon = http.request('OPTIONS', appUrl(APP_HOST, '/'), null, { tags: { ...tags, kind: 'auth-anon', name: 'OPTIONS / (no cookie)' }, redirects: 0, responseCallback: http.expectedStatuses(401, 302) });
    check(anon, { '쿠키 없음 → 401/302': (r) => r.status === 401 || r.status === 302 });
    const state = firstVisit(APP_HOST, tags);
    check(state, { 'ST-02 첫 방문 요청 수 ≥ 4': (s) => s.requests >= 4 });
    console.log(`첫 방문 요청 수=${state.requests}, ETag=${state.etag ? '있음' : '없음'}, 주기 요청 경로 수=${state.pollPaths.length}`);
    revisit(APP_HOST, state, tags);
    poll(APP_HOST, state, tags);
  }
  if (FULLSTACK_HOST) {
    const headers = { Cookie: appCookieHeader(env('FULLSTACK_COOKIE') ? 'FULLSTACK_COOKIE' : 'APP_COOKIE'), Accept: 'application/json', 'Sec-Fetch-Dest': 'empty', 'Sec-Fetch-Mode': 'same-origin' };
    for (const [name, path] of [['datalake', env('DATALAKE_PATH')], ['app-db', env('APPDB_PATH')]]) {
      if (!path) continue;
      const res = http.get(appUrl(FULLSTACK_HOST, path), { headers, tags: { ...tags, kind: name, name }, timeout: '75s' });
      check(res, { [`ST-05 ${name} 200`]: (r) => r.status === 200 });
    }
  }
  if (PORTAL) {
    const thumbnails = openAppStore(tags);
    console.log(`앱 스토어 썸네일 수=${thumbnails}`);
    unreadNotifications(tags);
  }
}

export const handleSummary = summaryWriter('ST-00', {
  title: '스모크',
  model: 'per-vu-iterations',
  unit: 'iteration',
  windows: [{ label: '01-smoke', from: 0, to: 60, target: 1 }],
  totalSec: 60,
  checks: { app: Boolean(APP_HOST), fullstack: Boolean(FULLSTACK_HOST), portal: Boolean(PORTAL) },
});
