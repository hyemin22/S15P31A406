// monitor/watchdog.sh(운영 측정 감시) 테스트. 가짜 kubectl·ssh를 PATH 앞에 두어 클러스터와 원격 서버에 접근하지 않습니다.
// 가짜 kubectl은 FAKE_NODES 파일의 줄 수만큼 노드를, FAKE_PODS 파일("<네임스페이스> <pod> <재시작…>")의 해당 네임스페이스 줄을 돌려줍니다.
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { BASH, withPath } from './mock-server.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
let fake;

before(() => {
  fake = fs.mkdtempSync(path.join(os.tmpdir(), 'lt-fake-kubectl-'));
  fs.writeFileSync(
    path.join(fake, 'kubectl'),
    [
      '#!/usr/bin/env bash',
      'ns=; prev=',
      'for a in "$@"; do [ "$prev" = -n ] && ns=$a; prev=$a; done',
      'case " $* " in',
      '  *" get nodes "*) cat "$FAKE_NODES" ;;',
      '  *" get pods "*) awk -v ns="$ns" \'$1 == ns { $1 = ""; sub(/^ /, ""); print }\' "$FAKE_PODS" ;;',
      'esac',
      '',
    ].join('\n'),
    { mode: 0o755 },
  );
  // Git Bash는 /usr/bin을 PATH 앞에 두어 가짜 ssh 파일보다 진짜 ssh를 먼저 찾으므로, BASH_ENV로 함수를 덮어씁니다.
  fs.writeFileSync(path.join(fake, 'fake-ssh.sh'), 'ssh() { echo "$*" >> "$FAKE_SSH_LOG"; }\n');
});
after(() => fs.rmSync(fake, { recursive: true, force: true }));

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// 감시를 띄우고, steps(측정 중 바꿀 일)를 차례로 한 뒤 끝 신호를 주고 끝날 때까지 기다립니다.
async function watch({ pods, nodes = 'n1\nn2\n', tailSec = 3, during = async () => {}, afterStop = async () => {} }) {
  const dir = fs.mkdtempSync(path.join(fake, 'out-'));
  const files = { nodes: path.join(dir, 'nodes.txt'), pods: path.join(dir, 'pods.txt'), ssh: path.join(dir, 'ssh.log') };
  fs.writeFileSync(files.nodes, nodes);
  fs.writeFileSync(files.pods, pods);
  const env = withPath(
    { ...process.env, FAKE_NODES: files.nodes, FAKE_PODS: files.pods, FAKE_SSH_LOG: files.ssh, BASH_ENV: path.join(fake, 'fake-ssh.sh'), WATCHDOG_INTERVAL_SEC: '1', WATCHDOG_TAIL_SEC: String(tailSec) },
    fake,
  );
  const child = spawn(BASH, [path.join(ROOT, 'monitor/watchdog.sh'), 'ctx', 'ec2-user@remote', 'key.pem', dir], { env, stdio: ['ignore', 'pipe', 'pipe'] });
  let stderr = '';
  child.stderr.on('data', (d) => { stderr += d; });
  const exited = new Promise((r) => child.on('exit', r));
  await sleep(1500);
  await during(files);
  fs.writeFileSync(path.join(dir, 'watchdog.stop'), '');
  await afterStop(files);
  const code = await Promise.race([exited, sleep(20000).then(() => { child.kill(); return 'timeout'; })]);
  const log = fs.readFileSync(path.join(dir, 'watchdog.log'), 'utf8');
  const ssh = fs.existsSync(files.ssh) ? fs.readFileSync(files.ssh, 'utf8') : '';
  return { code, log, ssh, stderr, stopLeft: fs.existsSync(path.join(dir, 'watchdog.stop')) };
}

const PODS = ['gscode auth-a 0', 'gscode-gateway static-gateway-a 0 0', 'envoy-gateway-system envoy-gateway-a 1', ''].join('\n');

test('측정 중 재시작이 늘면 원격 k6를 멈추고 늘어난 pod를 적는다', async () => {
  const r = await watch({
    pods: PODS,
    during: async (f) => {
      fs.writeFileSync(f.pods, PODS.replace('auth-a 0', 'auth-a 2'));
      await sleep(2500);
    },
  });
  assert.equal(r.code, 0, r.stderr);
  assert.match(r.log, /감시 시작: 노드 2대, 재시작 합계 1/);
  assert.match(r.log, /중단: 노드 2→2대, 재시작 합계 1→3 \(gscode\/auth-a 0→2\)\. 원격 k6를 멈춥니다/);
  assert.match(r.ssh, /ec2-user@remote docker ps -q --filter ancestor=grafana\/k6/);
  assert.doesNotMatch(r.log, /측정 끝 뒤/);
  assert.match(r.log, /감시 끝: 노드 2대, 재시작 합계 3 \(시작 1\)/);
});

test('측정이 끝난 뒤 재시작해도 끝 뒤 확인 시간 안이면 기록한다(k6는 멈추지 않음)', async () => {
  // 2026-11-20 ST-04: 측정이 끝나고 약 20초 뒤 Envoy Gateway 컨트롤러가 재시작해 감시가 놓쳤습니다.
  const r = await watch({
    pods: PODS,
    tailSec: 4,
    afterStop: async (f) => {
      await sleep(1800);
      fs.writeFileSync(f.pods, PODS.replace('envoy-gateway-a 1', 'envoy-gateway-a 2'));
    },
  });
  assert.equal(r.code, 0, r.stderr);
  assert.match(r.log, /측정 끝 뒤 발견: 노드 2→2대, 재시작 합계 1→2 \(envoy-gateway-system\/envoy-gateway-a 1→2\)/);
  assert.match(r.stderr, /측정 끝 뒤 발견/);
  assert.equal(r.ssh, '');
  assert.match(r.log, /감시 끝: 노드 2대, 재시작 합계 2 \(시작 1\)/);
});

test('변화가 없으면 끝 뒤 확인 시간만큼 더 보고 끝난다', async () => {
  const started = Date.now();
  const r = await watch({ pods: PODS, tailSec: 2 });
  assert.equal(r.code, 0, r.stderr);
  assert.ok(Date.now() - started >= 1500 + 2000, '끝 신호 뒤 끝 뒤 확인 시간을 기다려야 합니다');
  assert.doesNotMatch(r.log, /중단|발견/);
  assert.match(r.log, /감시 끝: 노드 2대, 재시작 합계 1 \(시작 1\)/);
  assert.equal(r.ssh, '');
  assert.equal(r.stopLeft, false, '끝 신호 파일은 감시가 지웁니다');
});

test('새로 생긴 pod의 재시작과 노드 증가도 센다', async () => {
  const r = await watch({
    pods: PODS,
    during: async (f) => {
      fs.writeFileSync(f.pods, `${PODS}gscode auth-b 1\n`);
      fs.writeFileSync(f.nodes, 'n1\nn2\nn3\n');
      await sleep(2500);
    },
  });
  assert.match(r.log, /중단: 노드 2→3대, 재시작 합계 1→2 \(gscode\/auth-b 0→1\)/);
});

test('WATCHDOG_TAIL_SEC=0이면 끝 신호 뒤 바로 끝난다', async () => {
  const r = await watch({
    pods: PODS,
    tailSec: 0,
    afterStop: async (f) => {
      await sleep(1500);
      fs.writeFileSync(f.pods, PODS.replace('auth-a 0', 'auth-a 1'));
    },
  });
  assert.doesNotMatch(r.log, /발견/);
  assert.match(r.log, /감시 끝/);
});
