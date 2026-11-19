// 실제 k6(Docker 이미지)를 가짜 HTTPS 서버에 돌려 사전 확인·ST-04 동시 접속·로컬 리허설을 확인합니다.
// Docker·k6 이미지·openssl이 없으면 건너뜁니다. 운영이나 로컬 E2E 서버에는 요청하지 않습니다.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { BASH, fakeJwt, GOOD_COOKIE, makeCert, startMock } from './mock-server.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const IMAGE = process.env.K6_IMAGE || 'grafana/k6:1.3.0';
const RUN_ID = `test-k6-${process.pid}`;
const dockerOk = spawnSync('docker', ['image', 'inspect', IMAGE], { stdio: 'ignore' }).status === 0;
const cert = dockerOk ? makeCert() : undefined;
const skip = !dockerOk ? `Docker 또는 ${IMAGE} 이미지가 없음` : !cert ? 'openssl이 없음' : false;

const TOKEN = fakeJwt(Math.floor(Date.now() / 1000) + 3600);
let mock;
before(async () => {
  if (!skip) mock = await startMock({ cert, portalToken: TOKEN, largeDelayMs: 600 });
});
after(async () => {
  if (mock) await mock.close();
  fs.rmSync(path.join(ROOT, 'results', RUN_ID), { recursive: true, force: true });
});

function env(extra = {}) {
  const host = `host.docker.internal:${mock.port}`;
  const base = { ...process.env };
  for (const k of ['TARGET_NAME', 'REMOTE_HOST', 'SAMPLE_K8S_CONTEXT', 'SAMPLE_LOCAL_TARGETS', 'OPS_DB_PSQL', 'RESULT_SUFFIX']) delete base[k];
  return {
    ...base,
    LOADTEST_ENV: path.join(ROOT, 'tests', 'no-such.env'),
    RUN_ID,
    TARGET_NAME: 'local',
    INSECURE_TLS: '1',
    APP_HOST: host,
    APP_COOKIE: GOOD_COOKIE,
    LARGE_PATH: '/large.bin',
    FULLSTACK_HOST: host,
    DATALAKE_PATH: '/api/data',
    PORTAL_ORIGIN: `https://${host}`,
    PORTAL_TOKEN: TOKEN,
    ...extra,
  };
}

// 가짜 서버가 같은 프로세스에 있으므로 비동기로 돌려야 응답할 수 있습니다.
function run(script, args, extra) {
  return new Promise((resolve) => {
    const child = spawn(BASH, [path.join(ROOT, script), ...args], { env: env(extra) });
    let out = '';
    child.stdout.on('data', (d) => (out += d));
    child.stderr.on('data', (d) => (out += d));
    child.on('close', (code) => resolve({ code, out }));
  });
}

test('사전 확인: 끊긴 쿠키면 본 측정을 시작하지 않는다', { skip, timeout: 120000 }, async () => {
  const r = await run('run.sh', ['st01'], { APP_COOKIE: 'expired-session', RESULT_SUFFIX: 'badcookie', RATES: '2', HOLD_SEC: '2', RAMP_SEC: '1' });
  assert.equal(r.code, 3, r.out);
  assert.match(r.out, /사전 확인 실패: APP_COOKIE 로그인 세션 유효/);
  const dir = path.join(ROOT, 'results', RUN_ID, 'ST-01-badcookie');
  assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'precheck.json'), 'utf8')).passed, false);
  assert.ok(!fs.existsSync(path.join(dir, 'summary.json')), '본 측정 결과가 생기면 안 됨');
});

test('사전 확인: 포털 토큰이 측정 끝까지 남아 있지 않으면 시작하지 않는다', { skip, timeout: 120000 }, async () => {
  const short = fakeJwt(Math.floor(Date.now() / 1000) + 20);
  const r = await run('run.sh', ['st07'], { PORTAL_TOKEN: short, RESULT_SUFFIX: 'shorttoken', USERS: '2', DURATION_SEC: '10', RAMP_SEC: '2' });
  assert.equal(r.code, 3, r.out);
  assert.match(r.out, /사전 확인 실패: 포털 토큰이 측정 끝까지 유효/);
});

test('ST-04: 같은 단계의 사용자가 큰 파일을 동시에 받는다', { skip, timeout: 180000 }, async () => {
  const before = mock.stats.byPath['GET /large.bin'] || 0;
  mock.stats.largeMaxInFlight = 0;
  const r = await run('run.sh', ['st04'], { RESULT_SUFFIX: 'waves', USERS: '3,6', WAVES: '2', WAVE_SEC: '4' });
  assert.equal(r.code, 0, r.out);
  // 사전 확인 1건 + (3 + 6)명 × 2묶음
  assert.equal(mock.stats.byPath['GET /large.bin'] - before, 1 + 18);
  // 큰 파일 응답을 0.6초 늦추므로, 6명 묶음이면 거의 6건이 한꺼번에 서버에 머뭅니다.
  assert.ok(mock.stats.largeMaxInFlight >= 5, `동시 큰 파일 ${mock.stats.largeMaxInFlight}`);
  const report = JSON.parse(fs.readFileSync(path.join(ROOT, 'results', RUN_ID, 'ST-04-waves', 'report.json'), 'utf8'));
  assert.deepEqual(report.meta.windows.map((w) => w.label), ['01-3users', '02-6users']);
});

test('리허설: 모든 시나리오를 짧게 한 번씩 돌려 통과한다', { skip, timeout: 900000 }, async () => {
  const r = await run('rehearse.sh', [], {});
  assert.equal(r.code, 0, r.out.slice(-3000));
  assert.equal((r.out.match(/\| 통과 \|/g) || []).length, 10, r.out.slice(-3000));
});
