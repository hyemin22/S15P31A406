// 테스트용 HTTPS 가짜 서버: 앱 주소(auth 판정·머리말·앱 파일·큰 파일)와 포털 API를 흉내 냅니다.
// k6 컨테이너가 host.docker.internal:<포트>로 부르고, 서버는 요청 수와 큰 파일 동시 요청 수를 셉니다.
import https from 'node:https';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';

export const GOOD_COOKIE = 'good-session';

// Windows에서 PATH의 bash가 WSL일 수 있어 Git Bash를 직접 고릅니다(LOADTEST_BASH로 바꿈).
const GIT_BASH = 'C:\\Program Files\\Git\\bin\\bash.exe';
export const BASH = process.env.LOADTEST_BASH || (process.platform === 'win32' && fs.existsSync(GIT_BASH) ? GIT_BASH : 'bash');

/** 환경 변수의 PATH 키(Windows는 Path일 수 있음) 앞에 폴더를 더한 새 환경을 돌려줍니다. */
export function withPath(env, dir) {
  const key = Object.keys(env).find((k) => k.toUpperCase() === 'PATH') || 'PATH';
  return { ...env, [key]: `${dir}${path.delimiter}${env[key] || ''}` };
}

/** 자체 서명 인증서를 임시 폴더에 만듭니다(Git Bash의 openssl). 없으면 undefined. */
export function makeCert() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'lt-cert-'));
  try {
    execFileSync(BASH, ['-c', `MSYS_NO_PATHCONV=1 openssl req -x509 -newkey rsa:2048 -nodes -keyout "${dir}/key.pem" -out "${dir}/cert.pem" -days 1 -subj /CN=localhost`], { stdio: 'ignore' });
    return { key: fs.readFileSync(path.join(dir, 'key.pem')), cert: fs.readFileSync(path.join(dir, 'cert.pem')) };
  } catch (_) {
    return undefined;
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}

/** JWT 모양의 토큰(서명 없음). 가짜 서버는 문자열이 같은지만 봅니다. */
export function fakeJwt(expSec) {
  const b64 = (o) => Buffer.from(JSON.stringify(o)).toString('base64url');
  return `${b64({ alg: 'none' })}.${b64({ sub: 'test', exp: expSec })}.sig`;
}

export function startMock({ cert, portalToken, largeDelayMs = 400 }) {
  const stats = { requests: 0, byPath: {}, largeInFlight: 0, largeMaxInFlight: 0 };
  const shell = '<html><head><script type="module" src="/_gscode/shell.js"></script><link rel="stylesheet" href="/_gscode/shell.css"></head><body></body></html>';
  const app = '<html><head><script type="module" src="/assets/app.js"></script><link rel="stylesheet" href="/assets/app.css"></head><body></body></html>';
  const server = https.createServer(cert, (req, res) => {
    const url = new URL(req.url, 'https://mock');
    const p = url.pathname;
    stats.requests++;
    stats.byPath[`${req.method} ${p}`] = (stats.byPath[`${req.method} ${p}`] || 0) + 1;
    const send = (status, body = '', headers = {}) => {
      res.writeHead(status, headers);
      res.end(body);
    };
    if (p.startsWith('/api/v1/')) {
      if (req.headers.authorization !== `Bearer ${portalToken}`) return send(401);
      if (p === '/api/v1/projects') return send(200, JSON.stringify({ data: [{ thumbnailUrl: '/thumb/1.png' }, { thumbnailUrl: '/thumb/2.png' }] }), { 'Content-Type': 'application/json' });
      if (p === '/api/v1/notifications') return send(200, JSON.stringify({ data: [] }), { 'Content-Type': 'application/json' });
      return send(404);
    }
    if (p.startsWith('/thumb/')) return send(200, Buffer.alloc(2048), { 'Content-Type': 'image/png' });
    // 그 밖은 앱 주소: auth 판정을 흉내 냅니다(로그인 세션 쿠키가 아니면 401).
    if (!(req.headers.cookie || '').includes(`__Host-gscode_browser=${GOOD_COOKIE}`)) return send(401, 'login required');
    if (req.method === 'OPTIONS') return send(405);
    if (p === '/') {
      if (req.headers['sec-fetch-dest'] === 'document') return send(200, shell, { 'Content-Type': 'text/html' });
      if (req.headers['if-none-match'] === '"v1"') return send(304);
      return send(200, app, { 'Content-Type': 'text/html', ETag: '"v1"' });
    }
    if (p === '/_gscode/auth/session') return send(200, '{"appName":"mock"}', { 'Content-Type': 'application/json' });
    if (p === '/api/data') return send(200, '{"rows":[]}', { 'Content-Type': 'application/json' });
    if (p === '/large.bin') {
      stats.largeInFlight++;
      stats.largeMaxInFlight = Math.max(stats.largeMaxInFlight, stats.largeInFlight);
      setTimeout(() => {
        stats.largeInFlight--;
        send(200, Buffer.alloc(64 * 1024), { 'Content-Type': 'application/octet-stream' });
      }, largeDelayMs);
      return undefined;
    }
    if (p.startsWith('/_gscode/') || p.startsWith('/assets/')) return send(200, 'x'.repeat(512));
    return send(404);
  });
  return new Promise((resolve) => {
    server.listen(0, '0.0.0.0', () => resolve({ port: server.address().port, stats, close: () => new Promise((r) => server.close(r)) }));
  });
}
