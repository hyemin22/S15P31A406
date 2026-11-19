// 측정 직전 사전 확인 (ST-00 사전 확인, S15P31A406-604). run.sh가 시나리오마다 본 측정 직전에 같은 실행 경로(로컬 Docker 또는 원격 서버)로 돌립니다.
// 하나라도 실패하면 k6가 0이 아닌 코드로 끝나고, run.sh는 본 측정을 시작하지 않습니다.
// - 값이 k6까지 전달됐는지: 2026-11-19 ST-04 첫 실행은 APP_COOKIE가 k6에 전달되지 않아 요청을 하나도 보내지 못했습니다.
// - 쿠키가 아직 로그인 세션인지: 2026-11-17 ST-08은 세션이 끊긴 쿠키로 30분 동안 오류 화면만 받아 26GB를 썼습니다.
// - 포털 토큰이 측정이 끝날 때까지 유효한지(PRECHECK_MIN_SEC초 이상 남았는지).
// PRECHECK_NEEDS(쉼표 구분): app(APP_HOST·APP_COOKIE), large(LARGE_PATH), fullstack(FULLSTACK_HOST·쿠키), portal(PORTAL_ORIGIN·PORTAL_TOKEN).
// 요청은 항목마다 1~2건이고, Athena를 읽는 API(DATALAKE_PATH)는 부르지 않습니다(앱 하루 한도).
import http from 'k6/http';
import encoding from 'k6/encoding';
import { check } from 'k6';
import { appUrl, env, numberEnv, SUBRESOURCE, tlsOptions } from '../lib/common.js';

export const options = {
  ...tlsOptions(),
  scenarios: { precheck: { executor: 'per-vu-iterations', vus: 1, iterations: 1, maxDuration: '90s' } },
  // 확인 하나라도 실패하면 k6 종료 코드가 0이 아닙니다(임계값 실패 99).
  thresholds: { checks: ['rate==1'] },
};

const NEEDS = env('PRECHECK_NEEDS', 'app')
  .split(',')
  .map((v) => v.trim())
  .filter(Boolean);
const MIN_SEC = numberEnv('PRECHECK_MIN_SEC', 0);
const PRECHECK_TAGS = { stage: 'precheck' };

// k6 1.x 요약에는 check별 결과가 비어 있어, 확인마다 결과를 바로 로그로 남깁니다(k6.log·precheck.log).
function verify(name, ok) {
  check(null, { [name]: () => ok });
  console.log(`사전 확인 ${ok ? '통과' : '실패'}: ${name}`);
  return ok;
}

function present(name) {
  const ok = Boolean(env(name));
  if (!ok) console.error(`사전 확인: ${name} 값이 k6에 전달되지 않았습니다. 설정 파일(LOADTEST_ENV)과 셸 환경 변수를 확인하세요.`);
  return verify(`${name} 전달됨`, ok);
}

// __Host- 쿠키는 앱 주소마다 따로이므로 주소마다 따로 확인합니다. 머리말 세션 조회는 앱 요청과 같은 판정을 합니다.
function appSession(hostVar, cookieVar) {
  const ok = present(hostVar) & present(cookieVar);
  if (!ok) return;
  const host = env(hostVar);
  const cookie = `__Host-gscode_browser=${env(cookieVar)}`;
  const res = http.get(appUrl(host, '/_gscode/auth/session'), {
    headers: { Cookie: cookie, Accept: 'application/json', 'Sec-Fetch-Dest': 'empty', 'Sec-Fetch-Mode': 'cors' },
    tags: { ...PRECHECK_TAGS, kind: 'precheck', name: `${hostVar} session` },
    redirects: 0,
    timeout: '20s',
    responseType: 'text',
  });
  const valid = verify(`${cookieVar} 로그인 세션 유효(${hostVar} 세션 조회 200)`, res.status === 200);
  if (!valid) console.error(`사전 확인: ${hostVar}의 세션 조회가 ${res.status}입니다. ${cookieVar}가 끊겼거나 다른 주소의 쿠키입니다. 브라우저에서 앱을 다시 열어 새 쿠키를 넣으세요.`);
  return cookie;
}

/** JWT의 exp(초)를 읽습니다. 형식이 아니면 undefined. */
function jwtExp(token) {
  try {
    const payload = JSON.parse(encoding.b64decode(token.split('.')[1], 'rawurl', 's'));
    return typeof payload.exp === 'number' ? payload.exp : undefined;
  } catch (_) {
    return undefined;
  }
}

export default function () {
  if (NEEDS.includes('app')) {
    const cookie = appSession('APP_HOST', 'APP_COOKIE');
    if (cookie) {
      // ST-01·09가 쓰는 경로: 인증을 통과한 뒤 정적 게이트웨이가 405로 끝냅니다.
      const res = http.request('OPTIONS', appUrl(env('APP_HOST'), '/'), null, { headers: { Cookie: cookie }, tags: { ...PRECHECK_TAGS, kind: 'precheck', name: 'OPTIONS /' }, redirects: 0, timeout: '20s' });
      verify(`OPTIONS / → 405(auth 통과, 받은 상태 ${res.status})`, res.status === 405);
      if (NEEDS.includes('large') && present('LARGE_PATH')) {
        const large = http.get(appUrl(env('APP_HOST'), env('LARGE_PATH')), { headers: { Cookie: cookie, ...SUBRESOURCE('image') }, tags: { ...PRECHECK_TAGS, kind: 'precheck', name: 'large asset' }, redirects: 0, timeout: '60s', responseType: 'none' });
        verify(`LARGE_PATH 200(받은 상태 ${large.status})`, large.status === 200);
        // /assets/ 파일은 정적 게이트웨이 캐시를 거칩니다(S15P31A406-595). 헤더가 없으면 사이드카로 바로 가는 파일입니다.
        console.log(`사전 확인: LARGE_PATH 캐시 상태 ${large.headers['X-Cache-Status'] || '없음(서버 캐시 안 함, 매번 사이드카)'}`);
      }
    }
  }
  if (NEEDS.includes('fullstack')) appSession('FULLSTACK_HOST', env('FULLSTACK_COOKIE') ? 'FULLSTACK_COOKIE' : 'APP_COOKIE');
  if (NEEDS.includes('portal') && present('PORTAL_ORIGIN') & present('PORTAL_TOKEN')) {
    const token = env('PORTAL_TOKEN');
    const exp = jwtExp(token);
    const left = exp === undefined ? undefined : Math.floor(exp - Date.now() / 1000);
    if (left === undefined) console.warn('사전 확인: PORTAL_TOKEN에서 만료 시각을 읽지 못해 남은 시간은 확인하지 않습니다.');
    else console.log(`사전 확인: 포털 토큰 남은 시간 ${left}초(필요 ${MIN_SEC}초)`);
    verify(`포털 토큰이 측정 끝까지 유효(남은 시간 ≥ ${MIN_SEC}초)`, left === undefined || left >= MIN_SEC);
    const origin = env('OPS_ORIGIN', env('PORTAL_ORIGIN'));
    const res = http.get(`${origin}/api/v1/notifications?unreadOnly=true&page=1&size=1`, {
      headers: { Authorization: `Bearer ${token}`, Accept: 'application/json' },
      tags: { ...PRECHECK_TAGS, kind: 'precheck', name: 'GET /api/v1/notifications' },
      timeout: '20s',
      responseType: 'none',
    });
    verify(`PORTAL_TOKEN 유효(알림 수 조회 200, 받은 상태 ${res.status})`, res.status === 200);
  }
}

// 결과는 요약 한 파일만 남깁니다. 본 측정의 summary.json·meta.json·raw.csv.gz와 섞이지 않게 이름을 따로 둡니다.
export function handleSummary(data) {
  const c = (data.metrics.checks && data.metrics.checks.values) || {};
  const passes = c.passes || 0;
  const fails = c.fails || 0;
  const passed = fails === 0 && passes > 0;
  return {
    stdout: passed ? `사전 확인 통과(${passes}건)
` : `사전 확인 실패 ${fails}건(통과 ${passes}건): 본 측정을 시작하지 않습니다.
`,
    [`${env('RESULT_DIR', '/results')}/precheck.json`]: JSON.stringify({ needs: NEEDS, minSec: MIN_SEC, passes, fails, passed }, null, 2),
  };
}
