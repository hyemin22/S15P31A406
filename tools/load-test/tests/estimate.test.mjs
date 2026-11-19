// 전송량 사전 계산(estimate.mjs)과 리허설 판정(rehearsal-check.mjs) 단위 테스트. 실행: tools/load-test에서 npm test
import { test } from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { estimate, stagedArea, usedBytes, SCENARIOS } from '../estimate.mjs';
import { judge } from '../report/rehearsal-check.mjs';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const RESULTS = path.resolve(HERE, '../../../docs/wiki/02-architecture/stress-test-results');
const GB = 1e9;
const near = (actual, expected, ratio) => assert.ok(Math.abs(actual - expected) <= expected * ratio, `${actual} ≉ ${expected} (±${ratio * 100}%)`);

test('단계 면적: 도착률은 첫 값에서 시작하고 VU는 0에서 시작한다', () => {
  assert.deepEqual(stagedArea([5, 15], 180, 10, true), { area: 10 * 5 + 180 * 5 + 10 * 10 + 180 * 15, seconds: 380 });
  assert.deepEqual(stagedArea([300], 1800, 30, false), { area: 30 * 150 + 1800 * 300, seconds: 1830 });
});

test('ST-02 기본값은 2026-11-17 실측(18,774 방문, 20.7GB)과 맞는다', () => {
  const e = estimate('st02', {});
  near(e.units, 18774, 0.01);
  near(e.bytes, (20652.8 + 106.5) * 1e6, 0.03);
});

test('ST-08 기본값은 2026-11-17 실측(6.89GB)과 10% 안에서 맞는다', () => {
  near(estimate('st08', {}).bytes, (6840.5 + 49.9) * 1e6, 0.1);
});

test('ST-04는 동시 사용자 단계 × 묶음 수만큼 첫 방문과 큰 파일을 받는다', () => {
  const e = estimate('st04', {});
  assert.equal(e.units, (50 + 100 + 200 + 400) * 3);
  assert.equal(e.durationSec, 4 * 3 * 20);
  near(e.bytes / e.units, 5.3e6, 0.02);
  // 큰 파일이 없다고 정하면(빈 값) 첫 방문만 셉니다.
  near(estimate('st04', { LARGE_PATH: '' }).bytes / e.units, 1.1e6, 0.02);
  assert.equal(estimate('st04', { USERS: '10,20', WAVES: '1', WAVE_SEC: '5' }).units, 30);
});

test('ST-09는 마지막 단계 추가 유지(기본 120초)를 더한다', () => {
  const st01 = estimate('st01', { RATES: '600,1200', HOLD_SEC: '120', RAMP_SEC: '10' });
  const st09 = estimate('st09', { RATES: '600,1200', HOLD_SEC: '120', RAMP_SEC: '10' });
  assert.equal(st09.units - st01.units, 120 * 1200);
  assert.equal(st09.durationSec - st01.durationSec, 120);
});

test('크기는 EST_* 변수로 바꿀 수 있다(앱이 바뀐 경우)', () => {
  const base = estimate('st06', {});
  const big = estimate('st06', { EST_STORE_OPEN_KB: '920' });
  near(big.bytes / base.bytes, 4, 0.02);
});

test('모든 시나리오를 계산할 수 있고 기본값 합계는 상한(50GB)을 넘는다', () => {
  const total = SCENARIOS.map((n) => estimate(n, {})).reduce((a, b) => a + b.bytes, 0);
  assert.ok(total > 50 * GB, `합계 ${total}`);
  assert.throws(() => estimate('st99', {}), /모르는 시나리오/);
});

test('이미 쓴 전송량은 결과 폴더의 summary.json을 합친다(2026-11-17 운영 66GB)', () => {
  const used = usedBytes(path.join(RESULTS, '20261117-prod-baseline'));
  assert.equal(used.runs.length, 8);
  near(used.bytes, 66.3 * GB, 0.01);
  assert.deepEqual(usedBytes(path.join(RESULTS, 'no-such-run')), { bytes: 0, runs: [] });
});

test('--shell은 run.sh가 읽는 숫자 값만 출력한다', () => {
  const out = execFileSync(process.execPath, [path.join(HERE, '../estimate.mjs'), 'st04', '--shell'], { env: { ...process.env, TRANSFER_CAP_GB: '7', USERS: '', LARGE_PATH: '/x' }, encoding: 'utf8' });
  const lines = out.trim().split(/\r?\n/);
  assert.ok(lines.every((l) => /^EST_[A-Z_]+=\d+$/.test(l)), out);
  assert.ok(lines.includes('EST_CAP_BYTES=7000000000'));
  assert.ok(lines.includes('EST_DURATION_SEC=240'));
});

test('리허설 판정: 요청이 없거나 check 실패가 있으면 실패', () => {
  assert.equal(judge({ stages: [{ requests: 10 }], checks: [{ name: 'a', passes: 10, fails: 0 }] }).ok, true);
  const none = judge({ stages: [{ requests: 0 }], checks: [] });
  assert.equal(none.ok, false);
  assert.match(none.text, /요청을 하나도 보내지 못함/);
  const failed = judge({ stages: [{ requests: 5 }], checks: [{ name: 'large-asset 200', passes: 3, fails: 2 }] });
  assert.equal(failed.ok, false);
  assert.match(failed.text, /large-asset 200/);
});
