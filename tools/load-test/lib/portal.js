// 포털 API 요청 (계획 8.3 ST-06·ST-07). 포털은 플랫폼 JWT(Bearer)만 확인하고 auth·Redis를 거치지 않습니다.
// 액세스 토큰은 5분이면 만료되므로 한 번 실행을 4분 이내로 나눕니다(계획 8.2).
import http from 'k6/http';
import { check } from 'k6';
import { env, guard, portalHeaders, required } from './common.js';

export const STORE_KINDS = ['store-list', 'thumbnail'];

function absolute(origin, url) {
  return /^https?:\/\//.test(url) ? url : `${origin}${url}`;
}

/** 앱 스토어 첫 화면: 운영 중 앱 목록 1건 + 보이는 썸네일 전부(지연 로딩 없음, 브라우저 캐시 없음). */
export function openAppStore(tags) {
  const origin = required('PORTAL_ORIGIN');
  const headers = portalHeaders();
  const size = env('STORE_PAGE_SIZE', '24');
  const list = http.get(`${origin}/api/v1/projects?status=OPERATING&page=1&size=${size}`, {
    headers,
    tags: { ...tags, kind: 'store-list', name: 'GET /api/v1/projects' },
    timeout: '30s',
    responseType: 'text',
  });
  guard(list);
  check(list, { 'store-list 200': (r) => r.status === 200 }, { kind: 'store-list' });
  let urls = [];
  try {
    urls = (list.json('data') || []).map((app) => app.thumbnailUrl).filter(Boolean);
  } catch (_) {
    urls = [];
  }
  if (urls.length) {
    const responses = http.batch(
      urls.map((u) => ['GET', absolute(origin, u), null, { headers: { Authorization: headers.Authorization }, tags: { ...tags, kind: 'thumbnail', name: 'GET thumbnail' }, timeout: '30s', responseType: 'none' }]),
    );
    responses.forEach((r) => guard(r) || check(r, { 'thumbnail 200': (x) => x.status === 200 }, { kind: 'thumbnail' }));
  }
  return urls.length;
}

/** 포털 알림 수 주기 조회(운영 관리 백엔드). */
export function unreadNotifications(tags) {
  const origin = env('OPS_ORIGIN', required('PORTAL_ORIGIN'));
  const res = http.get(`${origin}/api/v1/notifications?unreadOnly=true&page=1&size=1`, {
    headers: portalHeaders(),
    tags: { ...tags, kind: 'notifications', name: 'GET /api/v1/notifications' },
    timeout: '30s',
    responseType: 'none',
  });
  guard(res);
  check(res, { 'notifications 200': (r) => r.status === 200 }, { kind: 'notifications' });
}
