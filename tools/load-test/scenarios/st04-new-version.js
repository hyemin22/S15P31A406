// ST-04 정적 앱 새 버전 공개 직후 (계획 8.3). 테스트 앱을 새로 확인용 배포한 직후 실행합니다.
// 파일 경로에 빌드 digest가 들어가 모든 사용자가 파일을 다시 받습니다. 300명이 1분 안에 첫 방문하고,
// 큰 파일(LARGE_PATH, 3~5MB)을 함께 받아 서명 사이드카 메모리(256Mi)를 봅니다.
import http from 'k6/http';
import { check } from 'k6';
import { appCookieHeader, appUrl, env, kindThresholds, numberEnv, required, SUBRESOURCE, SUMMARY_TREND_STATS, summaryWriter, tlsOptions } from '../lib/common.js';
import { firstVisit, VISIT_KINDS } from '../lib/visit.js';

const USERS = numberEnv('USERS', 300);
const WITHIN = numberEnv('WITHIN_SEC', 60);
const SCENARIO = env('SCENARIO_ID', 'ST-04');
const KINDS = [...VISIT_KINDS, 'large-asset'];

export const options = {
  ...tlsOptions(),
  scenarios: {
    burst: {
      executor: 'constant-arrival-rate',
      rate: USERS,
      timeUnit: `${WITHIN}s`,
      duration: `${WITHIN}s`,
      preAllocatedVUs: numberEnv('PRE_VUS', 100),
      maxVUs: numberEnv('MAX_VUS', 1000),
    },
  },
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: kindThresholds(KINDS),
};

const HOST = required('APP_HOST');
const LARGE = env('LARGE_PATH', '');

export default function () {
  const tags = { stage: `01-${USERS}users/${WITHIN}s` };
  firstVisit(HOST, tags);
  if (LARGE) {
    const res = http.get(appUrl(HOST, LARGE), { headers: { Cookie: appCookieHeader(), ...SUBRESOURCE('image') }, tags: { ...tags, kind: 'large-asset', name: 'large asset' }, timeout: '60s', responseType: 'none' });
    check(res, { 'large-asset 200': (r) => r.status === 200 }, { kind: 'large-asset' });
  }
}

export const handleSummary = summaryWriter(SCENARIO, {
  title: '정적 앱 새 버전 공개 직후',
  model: 'constant-arrival-rate',
  unit: 'visit/s',
  windows: [{ label: `01-${USERS}users/${WITHIN}s`, from: 0, to: WITHIN, target: USERS / WITHIN }],
  totalSec: WITHIN,
  host: HOST,
  kinds: KINDS,
});
