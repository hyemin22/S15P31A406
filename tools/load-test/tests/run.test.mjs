// run.sh·rehearse.sh의 실행 전 단계(전송량 상한, 사전 확인, 로컬 전용 리허설) 테스트.
// 가짜 docker를 PATH 앞에 두어 k6를 실제로 돌리지 않고, 어떤 k6 실행을 요청했는지만 봅니다.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { BASH, withPath } from './mock-server.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const RUN_ID = `test-run-${process.pid}`;
let fake;

before(() => {
  fake = fs.mkdtempSync(path.join(os.tmpdir(), 'lt-fake-docker-'));
  fs.writeFileSync(
    path.join(fake, 'docker'),
    ['#!/usr/bin/env bash', 'echo "$*" >> "$FAKE_DOCKER_LOG"', 'case "$*" in *precheck.js*) exit "${FAKE_PRECHECK_CODE:-0}" ;; esac', 'exit "${FAKE_MAIN_CODE:-0}"', ''].join('\n'),
    { mode: 0o755 },
  );
});
after(() => {
  fs.rmSync(fake, { recursive: true, force: true });
  fs.rmSync(path.join(ROOT, 'results', RUN_ID), { recursive: true, force: true });
});

function run(script, args, env) {
  const log = path.join(fake, `calls-${Math.random().toString(36).slice(2)}.log`);
  const base = { ...process.env, LOADTEST_ENV: path.join(fake, 'no-such.env'), RUN_ID, FAKE_DOCKER_LOG: log };
  for (const k of ['APP_HOST', 'APP_COOKIE', 'FULLSTACK_HOST', 'PORTAL_TOKEN', 'PORTAL_ORIGIN', 'TARGET_NAME', 'REMOTE_HOST', 'SAMPLE_K8S_CONTEXT', 'SAMPLE_LOCAL_TARGETS', 'OPS_DB_PSQL']) delete base[k];
  const res = spawnSync(BASH, [path.join(ROOT, script), ...args], { env: withPath({ ...base, ...env }, fake), encoding: 'utf8', timeout: 60000 });
  const calls = fs.existsSync(log) ? fs.readFileSync(log, 'utf8').trim().split('\n').filter(Boolean) : [];
  return { code: res.status, out: `${res.stdout}${res.stderr}`, calls };
}

const APP = { TARGET_NAME: 'local', APP_HOST: 'stress.gscode.localhost', APP_COOKIE: 'secret-cookie-value' };

test('운영 측정은 예상 전송량이 상한을 넘으면 k6를 돌리지 않는다(종료 코드 4)', () => {
  const r = run('run.sh', ['st02'], { ...APP, TARGET_NAME: 'prod', RATES: '500', HOLD_SEC: '3600' });
  assert.equal(r.code, 4, r.out);
  assert.match(r.out, /전송량 상한/);
  assert.equal(r.calls.length, 0);
});

test('상한은 TRANSFER_CAP_GB로 바꿀 수 있고, 로컬은 상한을 넘어도 막지 않는다', () => {
  assert.equal(run('run.sh', ['st02'], { ...APP, TARGET_NAME: 'prod', RATES: '1', HOLD_SEC: '10', TRANSFER_CAP_GB: '0.001' }).code, 4);
  const local = run('run.sh', ['st02'], { ...APP, RATES: '500', HOLD_SEC: '3600' });
  assert.equal(local.code, 0, local.out);
  assert.match(local.out, /예상: 부하 약 60분/);
});

test('사전 확인이 실패하면 본 측정을 시작하지 않는다(종료 코드 3)', () => {
  const r = run('run.sh', ['st01'], { ...APP, FAKE_PRECHECK_CODE: '99' });
  assert.equal(r.code, 3, r.out);
  assert.equal(r.calls.length, 1);
  assert.match(r.calls[0], /scenarios\/precheck\.js/);
  assert.match(r.calls[0], /-e PRECHECK_NEEDS/);
  assert.match(r.calls[0], /--add-host stress\.gscode\.localhost:host-gateway/);
});

test('사전 확인을 통과하면 같은 값으로 본 측정을 돌리고, 쿠키 값은 명령줄에 나오지 않는다', () => {
  const r = run('run.sh', ['st04'], { ...APP, LARGE_PATH: '/large.bin' });
  assert.equal(r.code, 0, r.out);
  assert.equal(r.calls.length, 2);
  assert.match(r.calls[0], /precheck\.js/);
  assert.match(r.calls[1], /scenarios\/st04-new-version\.js/);
  assert.match(r.calls[1], /-e APP_COOKIE/);
  assert.ok(r.calls.every((c) => !c.includes('secret-cookie-value')));
});

test('ST-00과 PRECHECK=0은 사전 확인을 건너뛴다', () => {
  const smoke = run('run.sh', ['st00'], APP);
  assert.equal(smoke.calls.length, 1);
  assert.match(smoke.calls[0], /st00-smoke\.js/);
  const off = run('run.sh', ['st01'], { ...APP, PRECHECK: '0' });
  assert.equal(off.calls.length, 1);
  assert.match(off.calls[0], /st01-auth-limit\.js/);
});

test('*.localhost가 아닌 주소에는 --add-host를 붙이지 않는다', () => {
  const r = run('run.sh', ['st00'], { ...APP, APP_HOST: 'host.docker.internal:8443' });
  assert.ok(!r.calls[0].includes('--add-host'), r.calls[0]);
});

test('리허설은 운영 설정으로는 거절한다', () => {
  assert.equal(run('rehearse.sh', [], { ...APP, TARGET_NAME: 'prod' }).code, 2);
  assert.equal(run('rehearse.sh', [], { ...APP, REMOTE_HOST: 'ec2-user@example.invalid' }).code, 2);
});

test('리허설은 값이 없는 시나리오를 건너뛰고 이유를 표에 남긴다', () => {
  const r = run('rehearse.sh', [], { TARGET_NAME: 'local' });
  assert.equal(r.code, 0, r.out);
  assert.equal((r.out.match(/\| 건너뜀 \|/g) || []).length, 10, r.out);
  assert.equal(r.calls.length, 0);
});

test('리허설은 k6가 정상 종료해도 보고서·요청이 없으면 실패로 본다', () => {
  const r = run('rehearse.sh', ['st01'], APP);
  assert.equal(r.code, 1, r.out);
  assert.match(r.out, /\| st01 \| 실패 \| 보고서\(report\.json\)가 없음 \|/);
  // 짧은 설정이 run.sh까지 전달됐는지: 예상 부하 시간 = (2 + 5) × 2단계 = 14초
  assert.match(r.out, /예상: 부하 약 0분 14초/);
});
