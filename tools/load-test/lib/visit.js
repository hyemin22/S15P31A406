// 앱 화면 방문 구성 (계획 4절·8.3 ST-02·ST-03).
// 첫 방문: 머리말 문서 → 머리말 세션 조회 → 머리말 파일 → iframe 문서(앱 index.html) → 앱 정적 파일.
// 재방문: 머리말 문서 → 세션 조회 → iframe 문서(ETag로 304) 뒤 주기 요청.
// 앱마다 파일 이름이 달라 HTML에서 파일 경로를 읽습니다. 동적 import처럼 HTML에 없는 파일은 EXTRA_PATHS로 더합니다.
import http from 'k6/http';
import { check } from 'k6';
import { parseHTML } from 'k6/html';
import { appCookieHeader, appUrl, env, guard, NAVIGATE_DOCUMENT, NAVIGATE_IFRAME, SUBRESOURCE } from './common.js';

const EXTRA_PATHS = env('EXTRA_PATHS', '')
  .split(',')
  .map((v) => v.trim())
  .filter(Boolean);

export const VISIT_KINDS = ['shell-doc', 'shell-session', 'shell-asset', 'app-doc', 'app-asset'];
export const REVISIT_KINDS = ['shell-doc', 'shell-session', 'app-doc-304', 'poll'];

function assetPaths(body, keep) {
  if (!body) return [];
  const doc = parseHTML(body);
  const paths = new Set();
  doc.find('script[src]').each((_, el) => paths.add(el.attributes().src.value));
  doc.find('link[href]').each((_, el) => {
    const rel = (el.attributes().rel || {}).value || '';
    if (/stylesheet|modulepreload|icon|preload/.test(rel)) paths.add(el.attributes().href.value);
  });
  return [...paths].filter((p) => p.startsWith('/') && !p.startsWith('//') && keep(p));
}

function dest(path) {
  if (/\.(js|mjs)(\?|$)/.test(path)) return 'script';
  if (/\.css(\?|$)/.test(path)) return 'style';
  if (/\.(png|svg|jpg|jpeg|webp|ico|gif)(\?|$)/.test(path)) return 'image';
  if (/\.(woff2?|ttf|otf)(\?|$)/.test(path)) return 'font';
  return 'empty';
}

function ok(res, kind, expected) {
  guard(res);
  return check(res, { [`${kind} ${expected.join('/')}`]: (r) => expected.includes(r.status) }, { kind });
}

/** 캐시 없는 첫 방문. 이 VU가 다음 재방문에 쓸 ETag와 주기 요청 경로를 돌려줍니다. */
export function firstVisit(host, tags) {
  const cookie = appCookieHeader();
  const base = { Cookie: cookie };
  const t = (kind, name) => ({ tags: { ...tags, kind, name }, timeout: '30s' });

  const shell = http.get(appUrl(host, '/'), { headers: { ...base, ...NAVIGATE_DOCUMENT }, ...t('shell-doc', 'shell document'), responseType: 'text' });
  ok(shell, 'shell-doc', [200]);
  const session = http.get(appUrl(host, '/_gscode/auth/session'), { headers: { ...base, Accept: 'application/json', 'Sec-Fetch-Dest': 'empty', 'Sec-Fetch-Mode': 'cors' }, ...t('shell-session', '/_gscode/auth/session') });
  ok(session, 'shell-session', [200]);
  const shellAssets = assetPaths(shell.body, (p) => p.startsWith('/_gscode/'));
  if (shellAssets.length) {
    http.batch(shellAssets.map((p) => ['GET', appUrl(host, p), null, { headers: { ...base, ...SUBRESOURCE(dest(p)) }, ...t('shell-asset', 'shell asset') }])).forEach((r) => ok(r, 'shell-asset', [200]));
  }

  const app = http.get(appUrl(host, '/'), { headers: { ...base, ...NAVIGATE_IFRAME }, ...t('app-doc', 'app document'), responseType: 'text' });
  ok(app, 'app-doc', [200]);
  const appAssets = [...new Set([...assetPaths(app.body, (p) => !p.startsWith('/_gscode/')), ...EXTRA_PATHS])];
  const responses = appAssets.length
    ? http.batch(appAssets.map((p) => ['GET', appUrl(host, p), null, { headers: { ...base, ...SUBRESOURCE(dest(p)) }, ...t('app-asset', 'app asset'), responseType: 'none' }]))
    : [];
  responses.forEach((r) => ok(r, 'app-asset', [200]));

  return {
    etag: app.headers.Etag || app.headers.ETag || '',
    pollPaths: appAssets.filter((p) => /\.(css|json|svg)(\?|$)/.test(p)).slice(0, 3),
    requests: 3 + shellAssets.length + appAssets.length,
  };
}

/** 재방문: 머리말 문서와 세션은 매번 받고, 앱 index.html은 ETag로 304를 받습니다. */
export function revisit(host, state, tags) {
  const cookie = appCookieHeader();
  const base = { Cookie: cookie };
  const t = (kind, name) => ({ tags: { ...tags, kind, name }, timeout: '30s', responseType: 'none' });
  ok(http.get(appUrl(host, '/'), { headers: { ...base, ...NAVIGATE_DOCUMENT }, ...t('shell-doc', 'shell document') }), 'shell-doc', [200]);
  ok(http.get(appUrl(host, '/_gscode/auth/session'), { headers: { ...base, Accept: 'application/json', 'Sec-Fetch-Dest': 'empty', 'Sec-Fetch-Mode': 'cors' }, ...t('shell-session', '/_gscode/auth/session') }), 'shell-session', [200]);
  const cond = state.etag ? { 'If-None-Match': state.etag } : {};
  ok(http.get(appUrl(host, '/'), { headers: { ...base, ...NAVIGATE_IFRAME, ...cond }, ...t('app-doc-304', 'app document (304)') }), 'app-doc-304', state.etag ? [304] : [200]);
}

/** 사용 중 주기 요청: 작은 파일을 조건부로 다시 받습니다(304). 앱 쪽 일은 거의 없고 auth 판정이 주된 비용입니다. */
export function poll(host, state, tags) {
  const cookie = appCookieHeader();
  const paths = state.pollPaths.length ? state.pollPaths : ['/'];
  for (const p of paths) {
    const headers = p === '/' ? { Cookie: cookie, ...NAVIGATE_IFRAME } : { Cookie: cookie, ...SUBRESOURCE(dest(p)) };
    const res = http.get(appUrl(host, p), { headers, tags: { ...tags, kind: 'poll', name: 'poll' }, timeout: '30s', responseType: 'none' });
    ok(res, 'poll', [200, 304]);
  }
}
