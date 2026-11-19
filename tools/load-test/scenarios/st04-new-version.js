// ST-04 정적 앱 새 버전 공개 직후 (계획 8.3, S15P31A406-604에서 동시 접속 기준으로 다시 설계).
// 테스트 앱을 새로 확인용 배포한 직후 실행합니다. 파일 경로에 빌드 digest가 들어가 모든 사용자가 파일을 다시 받습니다.
//
// 2026-11-19 첫 측정은 도착률(초당 5명)로 돌려, 같은 리전에서는 방문 하나가 0.1초 안에 끝나 서명 사이드카가 동시에 든
// 큰 파일이 1~2개뿐이었습니다. 사이드카는 S3 응답을 메모리에 통째로 받으므로(한도 512Mi, pod 3개) 위험은 「동시에 받는 큰 파일 수」입니다.
// S15P31A406-595 뒤 /assets/ 파일은 nginx가 캐시하고 처음 받는 파일도 pod마다 한 번만 사이드카로 보내므로(proxy_cache_lock),
// 사이드카 메모리를 보려면 LARGE_PATH를 /assets/ 밖의 파일(캐시하지 않음)로, 캐시 잠금을 보려면 /assets/ 파일로 둡니다.
// S15P31A406-611 뒤에는 /assets/ 밖 파일도 캐시합니다(HTML과 50,000,000바이트 이상 제외). 자세한 것은 tools/load-test/README.md의 ST-04입니다.
// 그래서 같은 순간에 첫 방문을 시작하는 사용자 수(USERS)를 단계로 올립니다. 단계마다 USERS명이 WAVE_SEC마다 한꺼번에
// 첫 방문(머리말·세션·앱 문서·앱 파일) + 큰 파일(LARGE_PATH)을 받고, 이를 WAVES번 되풀이합니다.
// 사람이 몰리는 순간(새 버전 알림 뒤, 회의 시작에 같은 대시보드를 여는 경우)을 묶음 하나로 봅니다.
import http from 'k6/http';
import exec from 'k6/execution';
import { check, sleep } from 'k6';
import { appCookieHeader, appUrl, env, guard, kindThresholds, listEnv, numberEnv, required, stageAt, stageThresholds, SUBRESOURCE, SUMMARY_TREND_STATS, summaryWriter, tlsOptions } from '../lib/common.js';
import { firstVisit, VISIT_KINDS } from '../lib/visit.js';
import { DEFAULTS } from '../lib/defaults.js';

const D = DEFAULTS.st04;
const USERS = listEnv('USERS', D.USERS);
const WAVES = numberEnv('WAVES', D.WAVES);
const WAVE_SEC = numberEnv('WAVE_SEC', D.WAVE_SEC);
const SCENARIO = env('SCENARIO_ID', 'ST-04');
const KINDS = [...VISIT_KINDS, 'large-asset'];
const STAGE_SEC = WAVES * WAVE_SEC;

// 단계 하나 = k6 시나리오 하나(per-vu-iterations). 단계는 겹치지 않게 차례로 시작합니다.
const windows = USERS.map((users, i) => ({ label: `${String(i + 1).padStart(2, '0')}-${users}users`, from: i * STAGE_SEC, to: (i + 1) * STAGE_SEC, target: users }));
const scenarios = {};
windows.forEach((w) => {
  scenarios[`wave_${w.label}`] = {
    executor: 'per-vu-iterations',
    vus: w.target,
    iterations: WAVES,
    startTime: `${w.from}s`,
    // 마지막 묶음이 늦게 끝나도(시간 초과 60초) 다음 단계와 너무 겹치지 않게 멈춥니다.
    maxDuration: `${STAGE_SEC + 60}s`,
    gracefulStop: '5s',
  };
});

export const options = {
  ...tlsOptions(),
  scenarios,
  summaryTrendStats: SUMMARY_TREND_STATS,
  thresholds: { ...stageThresholds(windows, ['http_req_duration', 'http_req_failed']), ...kindThresholds(KINDS) },
};

const HOST = required('APP_HOST');
const LARGE = env('LARGE_PATH', '');

/** 이 VU의 다음 묶음 시작 시각(ms). 같은 단계의 VU는 모두 같은 시각에 깨어나 요청을 한꺼번에 보냅니다. */
function waveStartMs(scenarioStartMs, iteration, waveSec) {
  return scenarioStartMs + iteration * waveSec * 1000;
}

export default function () {
  const wait = waveStartMs(exec.scenario.startTime, exec.vu.iterationInScenario, WAVE_SEC) - Date.now();
  if (wait > 0) sleep(wait / 1000);
  const tags = { stage: stageAt(windows) };
  firstVisit(HOST, tags);
  if (LARGE) {
    const res = http.get(appUrl(HOST, LARGE), { headers: { Cookie: appCookieHeader(), ...SUBRESOURCE('image') }, tags: { ...tags, kind: 'large-asset', name: 'large asset' }, timeout: '60s', responseType: 'none' });
    guard(res);
    check(res, { 'large-asset 200': (r) => r.status === 200 }, { kind: 'large-asset' });
  }
}

export const handleSummary = summaryWriter(SCENARIO, {
  title: '정적 앱 새 버전 공개 직후 (동시 접속)',
  model: 'per-vu-iterations (wave)',
  unit: 'users',
  windows,
  totalSec: windows.length * STAGE_SEC,
  host: HOST,
  kinds: KINDS,
  waves: WAVES,
  waveSec: WAVE_SEC,
});
