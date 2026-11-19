#!/usr/bin/env node
// 시나리오별 예상 요청 수·전송량·부하 시간을 실행 전에 계산합니다(S15P31A406-604). 계획 8.7의 전송량 상한(한 번 측정 50GB)과 비교합니다.
//   node tools/load-test/estimate.mjs                 # 모든 시나리오 표(지금 환경 변수 기준)와 합계
//   node tools/load-test/estimate.mjs st02 st03       # 고른 시나리오만
//   node tools/load-test/estimate.mjs st02 --used tools/load-test/results/20261119-prod   # 이 측정에서 이미 쓴 전송량(실측)을 더해 비교
//   node tools/load-test/estimate.mjs st02 --shell    # run.sh용 KEY=VALUE 출력
// 시나리오 설정은 run.sh와 같은 환경 변수(RATES, USERS, HOLD_SEC ...)를 읽고, 없으면 lib/defaults.js의 기본값을 씁니다.
// 크기는 운영 측정의 k6 summary(data_received ÷ 요청·반복 수)에서 가져온 실측값이고, 앱이 바뀌면 EST_* 변수로 바꿉니다.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { DEFAULTS } from './lib/defaults.js';

const KB = 1e3;
const MB = 1e6;
const GB = 1e9;

// 실측 크기(받은 바이트). 근거: docs/wiki/02-architecture/stress-test-results/의 summary.json.
export const SIZE_DEFAULTS = {
  EST_VISIT_KB: 1100, // 첫 방문 1회(요청 10건). 2026-11-17 ST-02 1,100,077B/방문, 11-19 stress-static도 같음
  EST_VISIT_REQUESTS: 10,
  EST_LARGE_KB: 4200, // ST-04 큰 파일. 11-19 ST-04 5,307,993B/방문 - 첫 방문
  EST_AUTH_CHECK_KB: 0.4, // ST-01·09 OPTIONS / → 405. 11-17 387B, 11-19 365B
  EST_REVISIT_KB: 15, // 재방문(머리말 문서·세션·index.html 304)
  EST_POLL_KB: 130, // 주기 요청 한 번(작은 파일 2~3건, 조건부 요청이 아니라 매번 200). 11-17 ST-03 804KB/반복(POLLS=6)
  EST_POLL_REQUESTS: 2.25,
  EST_API_KB: 4, // ST-05 조회 1건. 11-17 3.8KB, 11-19 1.1KB 중 큰 값
  EST_STORE_OPEN_KB: 230, // ST-06 앱 스토어 화면 1번(목록 + 썸네일 7건). 11-19 228KB. 썸네일이 늘면 키움
  EST_STORE_REQUESTS: 8,
  EST_NOTIFICATION_KB: 1.2, // ST-07 알림 수 조회 1건. 11-17 1,184B
  EST_SENT_BYTES: 600, // 요청 1건에 보내는 바이트(헤더·쿠키). 11-17 ST-02 567B
};

// 상한(계획 8.7 「예산을 지키는 장치」): 한 번 측정에 50GB를 넘기지 않습니다.
export const DEFAULT_CAP_GB = 50;

export const SCENARIOS = ['st00', 'st01', 'st02', 'st03', 'st04', 'st05', 'st06', 'st07', 'st08', 'st09'];

function reader(env) {
  const raw = (name) => (env[name] === undefined || env[name] === '' ? undefined : env[name]);
  return {
    num: (name, fallback) => (raw(name) === undefined ? fallback : Number(raw(name))),
    list: (name, fallback) => (raw(name) === undefined ? fallback : String(raw(name)).split(',').map((v) => Number(v.trim()))),
    has: (name) => raw(name) !== undefined,
    defined: (name) => env[name] !== undefined,
    size: (name) => (raw(name) === undefined ? SIZE_DEFAULTS[name] : Number(raw(name))),
  };
}

// lib/common.js plan()과 같은 단계 설계: 단계마다 ramp초 동안 이전 값에서 올리고 hold초 유지합니다.
// 도착률(초당 건수)이면 면적이 요청·방문 수, VU면 면적이 VU·초입니다. 도착률 실행기는 startRate가 첫 값이라 첫 ramp도 첫 값 그대로입니다.
export function stagedArea(targets, holdSec, rampSec, startFromFirst) {
  let prev = startFromFirst ? targets[0] : 0;
  let area = 0;
  let seconds = 0;
  for (const t of targets) {
    area += (rampSec * (prev + t)) / 2 + holdSec * t;
    seconds += rampSec + holdSec;
    prev = t;
  }
  return { area, seconds };
}

/**
 * 시나리오 하나의 예상값. run.sh와 같은 환경 변수를 받습니다.
 * @returns {{ id, name, durationSec, units, unitLabel, requests, bytes, basis }}
 */
export function estimate(name, env = process.env) {
  const r = reader(env);
  const visitB = r.size('EST_VISIT_KB') * KB;
  const visitReq = r.size('EST_VISIT_REQUESTS');
  const sent = r.size('EST_SENT_BYTES');
  const out = (id, durationSec, units, unitLabel, requests, received, basis) => ({ id, name, durationSec, units, unitLabel, requests, bytes: received + requests * sent, basis });

  switch (name) {
    case 'st00':
      return out('ST-00', 60, 1, '회', 20, 2 * MB, '스모크 1회(첫 방문 + 경로별 1건)');
    case 'st01':
    case 'st09': {
      const d = DEFAULTS.st01;
      const s = stagedArea(r.list('RATES', d.RATES), r.num('HOLD_SEC', d.HOLD_SEC), r.num('RAMP_SEC', d.RAMP_SEC), true);
      const last = r.list('RATES', d.RATES).slice(-1)[0];
      const holdLast = r.num('HOLD_LAST_SEC', name === 'st09' ? DEFAULTS.st09.HOLD_LAST_SEC : d.HOLD_LAST_SEC);
      const reqs = s.area + holdLast * last;
      return out(name === 'st09' ? 'ST-09' : 'ST-01', s.seconds + holdLast, reqs, '건', reqs, reqs * r.size('EST_AUTH_CHECK_KB') * KB, 'OPTIONS / 1건 = 405 응답');
    }
    case 'st02': {
      const d = DEFAULTS.st02;
      const s = stagedArea(r.list('RATES', d.RATES), r.num('HOLD_SEC', d.HOLD_SEC), r.num('RAMP_SEC', d.RAMP_SEC), true);
      return out('ST-02', s.seconds, s.area, '방문', s.area * visitReq, s.area * visitB, '첫 방문 1회');
    }
    case 'st03':
    case 'st08': {
      const d = DEFAULTS[name];
      const polls = r.num('POLLS', d.POLLS);
      const think = r.num('THINK_SEC', d.THINK_SEC);
      const s =
        name === 'st03'
          ? stagedArea(r.list('USERS', d.USERS), r.num('HOLD_SEC', d.HOLD_SEC), r.num('RAMP_SEC', d.RAMP_SEC), false)
          : stagedArea([r.num('USERS', d.USERS)], r.num('DURATION_SEC', d.DURATION_SEC), r.num('RAMP_SEC', d.RAMP_SEC), false);
      // 반복 1회 = 재방문 + POLLS × (THINK초 쉬고 주기 요청). 반복 수 ≈ VU·초 ÷ 반복 시간.
      const iterations = s.area / Math.max(polls * think, 1);
      const reqs = iterations * (3 + polls * r.size('EST_POLL_REQUESTS'));
      const received = iterations * (r.size('EST_REVISIT_KB') + polls * r.size('EST_POLL_KB')) * KB;
      return out(name === 'st03' ? 'ST-03' : 'ST-08', s.seconds, iterations, '반복', reqs, received, `재방문 + 주기 요청 ${polls}번`);
    }
    case 'st04': {
      const d = DEFAULTS.st04;
      const users = r.list('USERS', d.USERS);
      const waves = r.num('WAVES', d.WAVES);
      const waveSec = r.num('WAVE_SEC', d.WAVE_SEC);
      // LARGE_PATH를 모르면(값이 정해지지 않음) 큰 파일을 받는다고 보고 크게 잡습니다.
      const large = r.defined('LARGE_PATH') ? r.has('LARGE_PATH') : true;
      const visits = users.reduce((a, b) => a + b, 0) * waves;
      const received = visits * (visitB + (large ? r.size('EST_LARGE_KB') * KB : 0));
      return out('ST-04', users.length * waves * waveSec, visits, '방문', visits * (visitReq + (large ? 1 : 0)), received, large ? '첫 방문 + 큰 파일' : '첫 방문(큰 파일 없음)');
    }
    case 'st05': {
      const d = DEFAULTS.st05;
      const users = r.num('USERS', d.USERS);
      const duration = r.num('DURATION_SEC', d.DURATION_SEC);
      const think = r.num('THINK_SEC', d.THINK_SEC);
      // 경로를 모르면 두 경로(DataLake·앱 DB)를 모두 부른다고 봅니다.
      const known = r.defined('DATALAKE_PATH') || r.defined('APPDB_PATH');
      const paths = known ? Number(r.has('DATALAKE_PATH')) + Number(r.has('APPDB_PATH')) : 2;
      const iterations = (users * duration) / Math.max(think, 1);
      const reqs = iterations * paths;
      return out('ST-05', duration, iterations, '반복', reqs, reqs * r.size('EST_API_KB') * KB, `조회 ${paths}건/반복`);
    }
    case 'st06': {
      const d = DEFAULTS.st06;
      const duration = r.num('DURATION_SEC', d.DURATION_SEC);
      const opens = r.num('RATE', d.RATE) * duration;
      return out('ST-06', duration, opens, '화면', opens * r.size('EST_STORE_REQUESTS'), opens * r.size('EST_STORE_OPEN_KB') * KB, '목록 + 썸네일');
    }
    case 'st07': {
      const d = DEFAULTS.st07;
      const users = r.num('USERS', d.USERS);
      const s = stagedArea([users], r.num('DURATION_SEC', d.DURATION_SEC), r.num('RAMP_SEC', d.RAMP_SEC), false);
      const reqs = s.area / Math.max(r.num('PERIOD_SEC', d.PERIOD_SEC), 1);
      return out('ST-07', s.seconds, reqs, '건', reqs, reqs * r.size('EST_NOTIFICATION_KB') * KB, '알림 수 조회 1건');
    }
    default:
      throw new Error(`모르는 시나리오: ${name}`);
  }
}

/** 측정 폴더(results/<RUN_ID>) 안 시나리오 결과의 실제 전송량(받은 + 보낸 바이트) 합. 사전 확인 결과는 summary.json이 없어 빠집니다. */
export function usedBytes(runDir) {
  if (!runDir || !fs.existsSync(runDir)) return { bytes: 0, runs: [] };
  const runs = [];
  for (const d of fs.readdirSync(runDir, { withFileTypes: true })) {
    const file = path.join(runDir, d.name, 'summary.json');
    if (!d.isDirectory() || !fs.existsSync(file)) continue;
    try {
      const m = JSON.parse(fs.readFileSync(file, 'utf8')).metrics || {};
      const v = (k) => (m[k] && m[k].values && m[k].values.count) || 0;
      runs.push({ name: d.name, bytes: v('data_received') + v('data_sent') });
    } catch (_) {
      // 쓰는 중인 파일은 건너뜁니다.
    }
  }
  return { bytes: runs.reduce((a, b) => a + b.bytes, 0), runs };
}

const gb = (b) => (b / GB).toFixed(b >= 10 * GB ? 1 : 2);
const int = (n) => Math.round(n).toLocaleString('en-US');
const minutes = (s) => (s / 60).toFixed(s >= 600 ? 0 : 1);

function main(argv) {
  const shell = argv.includes('--shell');
  const usedIdx = argv.indexOf('--used');
  const usedDir = usedIdx >= 0 ? argv[usedIdx + 1] : undefined;
  const names = argv.filter((a, i) => !a.startsWith('--') && (usedIdx < 0 || i !== usedIdx + 1));
  const list = names.length ? names : SCENARIOS;
  const capGB = Number(process.env.TRANSFER_CAP_GB || DEFAULT_CAP_GB);
  const rows = list.map((n) => estimate(n));
  const total = rows.reduce((a, b) => a + b.bytes, 0);
  const used = usedBytes(usedDir);

  if (shell) {
    // run.sh가 읽는 값: 이번 실행 예상 바이트·부하 시간(초), 이미 쓴 바이트, 상한 바이트.
    console.log(`EST_BYTES=${Math.round(total)}`);
    console.log(`EST_DURATION_SEC=${Math.round(rows.reduce((a, b) => a + b.durationSec, 0))}`);
    console.log(`EST_USED_BYTES=${Math.round(used.bytes)}`);
    console.log(`EST_CAP_BYTES=${Math.round(capGB * GB)}`);
    return;
  }
  console.log('| 시나리오 | 부하 시간(분) | 단위 수 | 요청 수 | 예상 전송량(GB) | 기준 |');
  console.log('| --- | ---: | ---: | ---: | ---: | --- |');
  for (const x of rows) console.log(`| ${x.id} | ${minutes(x.durationSec)} | ${int(x.units)} ${x.unitLabel} | ${int(x.requests)} | ${gb(x.bytes)} | ${x.basis} |`);
  console.log(`| **합계** | ${minutes(rows.reduce((a, b) => a + b.durationSec, 0))} | | ${int(rows.reduce((a, b) => a + b.requests, 0))} | **${gb(total)}** | |`);
  console.log('');
  if (usedDir) console.log(`이미 쓴 전송량(${usedDir}, 결과 ${used.runs.length}개): ${gb(used.bytes)}GB`);
  const sum = total + used.bytes;
  console.log(`${usedDir ? '이미 쓴 전송량 + 예상' : '예상 합계'} ${gb(sum)}GB / 상한 ${capGB}GB(계획 8.7, TRANSFER_CAP_GB) → ${sum > capGB * GB ? '상한 초과: 단계·시간을 줄이거나 측정을 나눕니다' : '상한 안'}`);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) main(process.argv.slice(2));
