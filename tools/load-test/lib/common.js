// 시나리오 공통 도구: 환경 변수, 단계(stage) 태그, 요약 저장.
// 쿠키·토큰 값은 로그나 결과 파일에 남기지 않습니다(요청 태그에도 넣지 않음).
import exec from 'k6/execution';
import { textSummary } from 'https://jslib.k6.io/k6-summary/0.1.0/index.js';

export function env(name, fallback) {
  const value = __ENV[name];
  return value === undefined || value === '' ? fallback : value;
}

export function required(name) {
  const value = env(name);
  if (value === undefined) throw new Error(`${name} 환경 변수가 필요합니다. tools/load-test/README.md를 보세요.`);
  return value;
}

export function numberEnv(name, fallback) {
  const value = env(name);
  return value === undefined ? fallback : Number(value);
}

export function listEnv(name, fallback) {
  const value = env(name);
  return value === undefined ? fallback : value.split(',').map((v) => Number(v.trim()));
}

// 앱 주소 요청. 앱 주소는 모든 요청이 auth 외부 인증을 거칩니다.
export function appUrl(host, path) {
  return `https://${host}${path}`;
}

export function appCookieHeader() {
  return `__Host-gscode_browser=${required('APP_COOKIE')}`;
}

export function portalHeaders() {
  return { Authorization: `Bearer ${required('PORTAL_TOKEN')}`, Accept: 'application/json' };
}

// 브라우저가 보내는 문서·iframe 이동 헤더. auth와 정적 게이트웨이가 Sec-Fetch-*로 경로를 나눕니다.
export const NAVIGATE_DOCUMENT = { 'Sec-Fetch-Dest': 'document', 'Sec-Fetch-Mode': 'navigate', Accept: 'text/html' };
export const NAVIGATE_IFRAME = { 'Sec-Fetch-Dest': 'iframe', 'Sec-Fetch-Mode': 'navigate', Accept: 'text/html' };
export const SUBRESOURCE = (dest) => ({ 'Sec-Fetch-Dest': dest, 'Sec-Fetch-Mode': 'no-cors' });

/**
 * 단계 설계: targets 값마다 hold 동안 유지하고, 단계 사이는 ramp 동안 올립니다.
 * k6 stages 배열과, 경과 시간으로 지금 단계 이름을 돌려주는 함수를 함께 만듭니다.
 * 단계 이름은 보고서의 표·그래프 구간에 그대로 쓰입니다.
 */
export function plan(targets, holdSec, rampSec, unit) {
  const stages = [];
  const windows = [];
  let t = 0;
  targets.forEach((target, i) => {
    const label = `${String(i + 1).padStart(2, '0')}-${target}${unit}`;
    stages.push({ target, duration: `${rampSec}s` });
    windows.push({ label: `ramp`, from: t, to: t + rampSec, target });
    t += rampSec;
    stages.push({ target, duration: `${holdSec}s` });
    windows.push({ label, from: t, to: t + holdSec, target });
    t += holdSec;
  });
  return { stages, windows, totalSec: t };
}

export function stageAt(windows) {
  const elapsed = exec.instance.currentTestRunDuration / 1000;
  for (const w of windows) if (elapsed >= w.from && elapsed < w.to) return w.label;
  return 'tail';
}

// 요약 표에 단계별 값이 나오도록, 판정에 쓰지 않는 하위 지표 임계값을 만듭니다.
export function stageThresholds(windows, metrics) {
  const t = {};
  for (const w of windows) {
    if (w.label === 'ramp') continue;
    for (const m of metrics) t[`${m}{stage:${w.label}}`] = m === 'http_req_failed' ? ['rate>=0'] : ['p(95)>=0'];
  }
  return t;
}

export function kindThresholds(kinds) {
  const t = {};
  for (const k of kinds) {
    t[`http_req_duration{kind:${k}}`] = ['p(95)>=0'];
    t[`http_req_failed{kind:${k}}`] = ['rate>=0'];
  }
  return t;
}

export const SUMMARY_TREND_STATS = ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max', 'count'];

/**
 * 결과 폴더(RESULT_DIR, run.sh가 넘김)에 요약 JSON과 실행 정보(meta.json)를 남깁니다.
 * meta에는 단계 구간을 넣어 보고서가 그래프에 구간을 그립니다.
 */
export function summaryWriter(scenarioId, meta) {
  return function handleSummary(data) {
    const dir = env('RESULT_DIR', '/results');
    const info = {
      scenario: scenarioId,
      target: env('TARGET_NAME', 'unknown'),
      startedAt: env('RUN_STARTED_AT', ''),
      ...meta,
    };
    return {
      stdout: textSummary(data, { indent: ' ', enableColors: false }),
      [`${dir}/summary.json`]: JSON.stringify(data, null, 2),
      [`${dir}/meta.json`]: JSON.stringify(info, null, 2),
    };
  };
}

export function tlsOptions() {
  // 로컬(mkcert)만 인증서 검증을 끕니다. 운영 측정에서는 켜 둡니다.
  return env('INSECURE_TLS', '0') === '1' ? { insecureSkipTLSVerify: true } : {};
}
