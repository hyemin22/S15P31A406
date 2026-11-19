#!/usr/bin/env node
// k6 결과 폴더 하나(run.sh의 출력)를 읽어 단계별 표·시계열 CSV·SVG 그래프·report.md·report.json을 만듭니다.
// 그래프는 Apache ECharts(서버 렌더링 SVG)로 그립니다. 먼저 tools/load-test에서 npm ci를 실행합니다. 입력: raw.csv.gz(k6 --out csv), summary.json, meta.json, server-*.csv(선택).
//   node tools/load-test/report/build-report.mjs <결과 폴더>
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import readline from 'node:readline';
import { lineChart, barChart, statusColor, ERROR_COLOR } from './svg.mjs';

const dir = process.argv[2];
if (!dir) {
  console.error('사용: node build-report.mjs <결과 폴더>');
  process.exit(2);
}
const BUCKET_MS = Number(process.env.BUCKET_SEC || 5) * 1000;
const readJson = (f) => (fs.existsSync(path.join(dir, f)) ? JSON.parse(fs.readFileSync(path.join(dir, f), 'utf8')) : null);
const meta = readJson('meta.json') || {};

function splitCsv(line) {
  const out = [];
  let cur = '';
  let quoted = false;
  for (let i = 0; i < line.length; i++) {
    const c = line[i];
    if (quoted) {
      if (c === '"' && line[i + 1] === '"') { cur += '"'; i++; }
      else if (c === '"') quoted = false;
      else cur += c;
    } else if (c === '"') quoted = true;
    else if (c === ',') { out.push(cur); cur = ''; }
    else cur += c;
  }
  out.push(cur);
  return out;
}

function quantile(sorted, q) {
  if (!sorted.length) return null;
  const pos = (sorted.length - 1) * q;
  const lo = Math.floor(pos);
  const hi = Math.ceil(pos);
  return sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo);
}

function stats(values) {
  const s = Float64Array.from(values).sort();
  return {
    count: s.length,
    p50: quantile(s, 0.5),
    p95: quantile(s, 0.95),
    p99: quantile(s, 0.99),
    max: s.length ? s[s.length - 1] : null,
    avg: s.length ? s.reduce((a, b) => a + b, 0) / s.length : null,
  };
}

function parseExtra(extra) {
  const tags = {};
  if (!extra) return tags;
  for (const kv of extra.split('&')) {
    const i = kv.indexOf('=');
    if (i > 0) tags[decodeURIComponent(kv.slice(0, i))] = decodeURIComponent(kv.slice(i + 1));
  }
  return tags;
}

// ---- k6 원본 읽기 ----
const buckets = new Map(); // t → {reqs, errs, durs:[], statuses:{}, vus}
const byStage = new Map(); // stage → {reqs, errs, durs:[], statuses:{}, from, to, dropped, iterations, iterDurs:[]}
const byKind = new Map(); // kind → {reqs, errs, durs:[], statuses:{}}
const checkCounts = new Map(); // check 이름 → {passes, fails}
let t0 = Infinity;
let tEnd = 0;

function bucket(ts) {
  const key = Math.floor(ts / BUCKET_MS) * BUCKET_MS;
  if (!buckets.has(key)) buckets.set(key, { reqs: 0, errs: 0, durs: [], statuses: {}, vus: null, dropped: 0 });
  return buckets.get(key);
}
function group(map, key) {
  if (!map.has(key)) map.set(key, { reqs: 0, errs: 0, durs: [], statuses: {}, from: Infinity, to: 0, dropped: 0, iterations: 0, iterDurs: [] });
  return map.get(key);
}

async function readRaw() {
  const file = path.join(dir, 'raw.csv.gz');
  if (!fs.existsSync(file)) return false;
  const rl = readline.createInterface({ input: fs.createReadStream(file).pipe(zlib.createGunzip()), crlfDelay: Infinity });
  let header = null;
  for await (const line of rl) {
    if (!line) continue;
    const cols = splitCsv(line);
    if (!header) {
      header = Object.fromEntries(cols.map((c, i) => [c, i]));
      continue;
    }
    const metric = cols[header.metric_name];
    let ts = Number(cols[header.timestamp]);
    if (ts < 1e11) ts *= 1000; // unix 초 형식이면 ms로 바꿉니다.
    const value = Number(cols[header.metric_value]);
    const tags = parseExtra(cols[header.extra_tags]);
    const stage = tags.stage;
    if (metric === 'http_reqs') {
      t0 = Math.min(t0, ts);
      tEnd = Math.max(tEnd, ts);
      const status = cols[header.status] || '0';
      const failed = cols[header.expected_response] === 'false';
      const b = bucket(ts);
      b.reqs++;
      if (failed) b.errs++;
      b.statuses[status] = (b.statuses[status] || 0) + 1;
      for (const g of [stage && group(byStage, stage), tags.kind && group(byKind, tags.kind)]) {
        if (!g) continue;
        g.reqs++;
        if (failed) g.errs++;
        g.statuses[status] = (g.statuses[status] || 0) + 1;
        g.from = Math.min(g.from, ts);
        g.to = Math.max(g.to, ts);
      }
    } else if (metric === 'http_req_duration') {
      bucket(ts).durs.push(value);
      if (stage) group(byStage, stage).durs.push(value);
      if (tags.kind) group(byKind, tags.kind).durs.push(value);
    } else if (metric === 'vus') {
      const b = bucket(ts);
      b.vus = Math.max(b.vus ?? 0, value);
    } else if (metric === 'dropped_iterations') {
      bucket(ts).dropped += value;
      if (stage) group(byStage, stage).dropped += value;
    } else if (metric === 'iterations') {
      if (stage) group(byStage, stage).iterations += value;
    } else if (metric === 'checks') {
      const name = cols[header.check] || '(이름 없음)';
      if (!checkCounts.has(name)) checkCounts.set(name, { name, passes: 0, fails: 0 });
      checkCounts.get(name)[value > 0 ? 'passes' : 'fails']++;
    } else if (metric === 'iteration_duration') {
      if (stage) group(byStage, stage).iterDurs.push(value);
    }
  }
  return true;
}

// ---- 서버 지표 읽기 ----
function readServerProcess() {
  const file = path.join(dir, 'server-process.csv');
  if (!fs.existsSync(file)) return null;
  const rows = fs.readFileSync(file, 'utf8').trim().split(/\r?\n/).slice(1).map((l) => l.split(','));
  const byTarget = {};
  for (const [ts, target, cpu, mem, threads] of rows) {
    if (cpu === '' || cpu === undefined) continue;
    (byTarget[target] ||= []).push({ ts: Number(ts), cpu: Number(cpu), mem: Number(mem), threads: Number(threads) });
  }
  return byTarget;
}

function readServerK8s() {
  const file = path.join(dir, 'server-k8s.csv');
  if (!fs.existsSync(file)) return null;
  const rows = fs.readFileSync(file, 'utf8').trim().split(/\r?\n/).slice(1).map((l) => l.split(','));
  const byPod = {};
  for (const [ts, ns, pod, ready, restarts, cpu, mem] of rows) {
    (byPod[`${ns}/${pod}`] ||= []).push({ ts: Number(ts), ready, restarts: restarts.split(';').map(Number).reduce((a, b) => a + b, 0), cpu: cpu === '' ? null : Number(cpu), mem: mem === '' ? null : Number(mem) });
  }
  return byPod;
}

// 누적 CPU 시간 표본에서 [from, to] 구간의 평균 사용 코어 수와 CPU 초를 구합니다.
function cpuBetween(samples, from, to) {
  const inside = samples.filter((s) => s.ts >= from && s.ts <= to);
  if (inside.length < 2) return null;
  const a = inside[0];
  const b = inside[inside.length - 1];
  const cpuSec = b.cpu - a.cpu;
  return { cores: cpuSec / ((b.ts - a.ts) / 1000), cpuSec, memMax: Math.max(...inside.map((s) => s.mem)), threadsMax: Math.max(...inside.map((s) => s.threads)) };
}

const fmt = (v, d = 1) => (v === null || v === undefined || Number.isNaN(v) ? '—' : Number(v).toFixed(d));
const pct = (v) => (v === null || v === undefined ? '—' : `${(v * 100).toFixed(2)}%`);
const statusText = (s) => Object.entries(s).sort((a, b) => b[1] - a[1]).map(([k, v]) => `${k}×${v}`).join(' ');

async function main() {
  const hasRaw = await readRaw();
  if (!hasRaw) {
    console.error(`raw.csv.gz가 없습니다: ${dir}`);
    process.exit(1);
  }
  const proc = readServerProcess();
  const k8s = readServerK8s();
  const windows = (meta.windows || []).filter((w) => w.label !== 'ramp');

  // 단계 표
  const stageRows = [];
  const labels = [...new Set([...windows.map((w) => w.label), ...[...byStage.keys()].filter((k) => k !== 'ramp' && k !== 'setup' && k !== 'tail').sort()])];
  for (const label of labels) {
    const g = byStage.get(label);
    if (!g) continue;
    const w = windows.find((x) => x.label === label);
    const durSec = Math.max(1, (g.to - g.from) / 1000);
    const st = stats(g.durs);
    const row = {
      stage: label,
      target: w ? w.target : null,
      seconds: Math.round(durSec),
      requests: g.reqs,
      rps: g.reqs / durSec,
      p50: st.p50,
      p95: st.p95,
      p99: st.p99,
      max: st.max,
      errorRate: g.reqs ? g.errs / g.reqs : 0,
      statuses: g.statuses,
      // dropped_iterations에는 요청 태그(stage)가 붙지 않으므로 단계 시각 안의 5초 구간을 더합니다.
      dropped: [...buckets.entries()].filter(([k]) => k >= g.from - BUCKET_MS && k <= g.to).reduce((a, [, b]) => a + b.dropped, 0),
      iterations: g.iterations,
      iterP95: g.iterDurs.length ? stats(g.iterDurs).p95 : null,
      server: {},
    };
    if (proc) {
      for (const [target, samples] of Object.entries(proc)) {
        const c = cpuBetween(samples, g.from, g.to);
        if (c) row.server[target] = { cores: c.cores, cpuMsPerReq: (c.cpuSec * 1000) / g.reqs, memMaxMiB: c.memMax / 1048576, threadsMax: c.threadsMax };
      }
    }
    stageRows.push(row);
  }

  // 요청 종류 표
  const kindRows = [...byKind.entries()].map(([kind, g]) => {
    const st = stats(g.durs);
    return { kind, requests: g.reqs, p50: st.p50, p95: st.p95, p99: st.p99, max: st.max, errorRate: g.reqs ? g.errs / g.reqs : 0, statuses: g.statuses };
  });

  // 시계열
  const keys = [...buckets.keys()].sort((a, b) => a - b);
  // 묶음은 벽시계 5초 경계로 잘려 처음·끝 묶음이 측정 구간을 다 덮지 않습니다. 실제로 덮은 구간의 가운데에 찍고
  // 그 길이(최소 1초)로 나눠, 선이 0초 앞에서 시작하거나 끝에서 처리량이 떨어져 보이지 않게 합니다.
  const series = keys.map((k) => {
    const b = buckets.get(k);
    const st = stats(b.durs);
    const from = Math.max(k, t0);
    const to = Math.min(k + BUCKET_MS, tEnd);
    const covered = to > from;
    const span = covered ? Math.max(1, (to - from) / 1000) : BUCKET_MS / 1000;
    const mid = covered ? (from + to) / 2 : k + BUCKET_MS / 2;
    return { t: Math.max(0, (mid - t0) / 1000), span, rps: b.reqs / span, errRps: b.errs / span, p50: st.p50, p95: st.p95, p99: st.p99, vus: b.vus, dropped: b.dropped, statuses: b.statuses };
  });
  const serverSeries = {};
  if (proc) {
    for (const [target, samples] of Object.entries(proc)) {
      const pts = [];
      for (let i = 1; i < samples.length; i++) {
        const a = samples[i - 1];
        const b = samples[i];
        pts.push({ t: (b.ts - t0) / 1000, cores: (b.cpu - a.cpu) / ((b.ts - a.ts) / 1000), memMiB: b.mem / 1048576 });
      }
      serverSeries[target] = pts;
    }
  }
  const k8sSeries = {};
  if (k8s) {
    for (const [pod, samples] of Object.entries(k8s)) {
      k8sSeries[pod] = samples.map((s) => ({ t: (s.ts - t0) / 1000, cpuM: s.cpu, memMi: s.mem, restarts: s.restarts, ready: s.ready }));
    }
  }

  // 구간(단계) 표시용: 요청 태그로 잰 실제 시각
  const bands = stageRows.map((r) => {
    const g = byStage.get(r.stage);
    return { label: r.stage, from: (g.from - t0) / 1000, to: (g.to - t0) / 1000 };
  });

  // ---- 파일 쓰기 ----
  fs.mkdirSync(path.join(dir, 'charts'), { recursive: true });
  const charts = [];
  const write = (name, svg, caption) => {
    fs.writeFileSync(path.join(dir, 'charts', name), svg);
    charts.push({ name, caption });
  };
  write('throughput.svg', lineChart({ title: '처리량 (초당 요청)', yLabel: 'req/s', bands, series: [
    { name: '전체', points: series.map((p) => [p.t, p.rps]) },
    { name: '실패', points: series.map((p) => [p.t, p.errRps]), color: ERROR_COLOR },
  ] }), '처리량과 실패 요청');
  write('latency.svg', lineChart({ title: '응답 시간 (ms)', yLabel: 'ms', bands, series: [
    { name: 'p50', points: series.map((p) => [p.t, p.p50]) },
    { name: 'p95', points: series.map((p) => [p.t, p.p95]) },
    { name: 'p99', points: series.map((p) => [p.t, p.p99]) },
  ], refLine: { y: 500, label: '합격선 p95 500ms' }, yScale: 'log' }), '응답 시간 백분위');
  const statusKeys = [...new Set(series.flatMap((p) => Object.keys(p.statuses)))].sort();
  write('status.svg', lineChart({ title: '상태 코드별 초당 응답', yLabel: 'req/s', bands, series: statusKeys.map((s) => ({ name: s === '0' ? '연결 실패/시간 초과' : s, points: series.map((p) => [p.t, (p.statuses[s] || 0) / p.span]), color: statusColor(s) })) }), '상태 코드');
  if (series.some((p) => p.vus !== null)) {
    write('vus.svg', lineChart({ title: '활성 VU', yLabel: 'VU', bands, series: [{ name: 'VU', points: series.filter((p) => p.vus !== null).map((p) => [p.t, p.vus]) }] }), '활성 가상 사용자');
  }
  if (Object.keys(serverSeries).length) {
    write('server-cpu.svg', lineChart({ title: '서버 CPU 사용 (코어)', yLabel: 'cores', bands, series: Object.entries(serverSeries).map(([n, pts]) => ({ name: n, points: pts.map((p) => [p.t, p.cores]) })) }), '서버 프로세스 CPU');
    write('server-mem.svg', lineChart({ title: '서버 메모리 (MiB)', yLabel: 'MiB', bands, series: Object.entries(serverSeries).map(([n, pts]) => ({ name: n, points: pts.map((p) => [p.t, p.memMiB]) })) }), '서버 프로세스 메모리(Working Set)');
  }
  const k8sCpu = Object.entries(k8sSeries).filter(([, pts]) => pts.some((p) => p.cpuM !== null));
  if (k8sCpu.length) {
    write('k8s-cpu.svg', lineChart({ title: 'pod CPU (millicores)', yLabel: 'm', bands, series: k8sCpu.map(([n, pts]) => ({ name: n.split('/')[1], points: pts.filter((p) => p.cpuM !== null).map((p) => [p.t, p.cpuM]) })) }), 'pod CPU');
  }
  if (stageRows.length > 1) {
    write('stages-p95.svg', barChart({ title: '단계별 p95 (ms)', items: stageRows.map((r) => ({ label: r.stage, value: r.p95, bad: r.p95 > 500 || r.errorRate >= 0.01 })), refLine: { y: 500, label: '500ms' } }), '단계별 p95');
  }

  // CSV
  const csv = (rows, cols) => [cols.join(','), ...rows.map((r) => cols.map((c) => (r[c] === null || r[c] === undefined ? '' : typeof r[c] === 'number' ? +r[c].toFixed(3) : r[c])).join(','))].join('\n') + '\n';
  fs.writeFileSync(path.join(dir, 'timeseries.csv'), csv(series.map((p) => ({ ...p, statuses: statusText(p.statuses) })), ['t', 'rps', 'errRps', 'p50', 'p95', 'p99', 'vus', 'dropped', 'statuses']));
  fs.writeFileSync(path.join(dir, 'stages.csv'), csv(stageRows.map((r) => ({ ...r, statuses: statusText(r.statuses), server: Object.entries(r.server).map(([n, s]) => `${n}:${s.cores.toFixed(2)}cores/${s.cpuMsPerReq.toFixed(3)}ms/req/${s.memMaxMiB.toFixed(0)}MiB`).join(' ') })), ['stage', 'target', 'seconds', 'requests', 'rps', 'p50', 'p95', 'p99', 'max', 'errorRate', 'dropped', 'iterations', 'iterP95', 'statuses', 'server']));

  // k6 1.x의 요약 JSON은 check별 결과가 비어 있어 원본의 checks 지표에서 셉니다.
  const checks = [...checkCounts.values()];
  const report = { meta, generatedAt: new Date().toISOString(), durationSec: (tEnd - t0) / 1000, stages: stageRows, kinds: kindRows, checks, series, serverSeries, k8sSeries, bands, charts: charts.map((c) => c.name) };
  fs.writeFileSync(path.join(dir, 'report.json'), JSON.stringify(report));
  fs.writeFileSync(path.join(dir, 'report.md'), markdown(report, charts));
  console.log(`보고서: ${path.join(dir, 'report.md')}`);
}


function markdown(r, charts) {
  const m = r.meta;
  const lines = [];
  lines.push(`# ${m.scenario || ''} ${m.title || ''}`.trim(), '');
  lines.push(`- 대상: ${m.target || '—'}${m.host ? ` (\`${m.host}\`)` : ''}`);
  lines.push(`- 시작: ${m.startedAt || '—'} · 부하 시간 ${fmt(r.durationSec / 60, 1)}분 · 모델 \`${m.model || '—'}\``);
  lines.push(`- 생성: ${r.generatedAt} (tools/load-test/report/build-report.mjs)`, '');
  lines.push('## 단계별 결과', '');
  const serverNames = [...new Set(r.stages.flatMap((s) => Object.keys(s.server)))];
  const head = ['단계', '목표', '실제 req/s', '요청 수', 'p50', 'p95', 'p99', 'max', '오류율', '상태 코드', '못 보낸 반복', ...serverNames.flatMap((n) => [`${n} CPU(코어)`, `${n} ms/req`, `${n} 메모리 MiB`])];
  lines.push(`| ${head.join(' | ')} |`, `| ${head.map(() => '---').join(' | ')} |`);
  for (const s of r.stages) {
    lines.push(`| ${[s.stage, s.target ?? '—', fmt(s.rps), s.requests, fmt(s.p50), fmt(s.p95), fmt(s.p99), fmt(s.max, 0), pct(s.errorRate), statusText(s.statuses), s.dropped || 0, ...serverNames.flatMap((n) => (s.server[n] ? [fmt(s.server[n].cores, 2), fmt(s.server[n].cpuMsPerReq, 3), fmt(s.server[n].memMaxMiB, 0)] : ['—', '—', '—']))].join(' | ')} |`);
  }
  lines.push('', '- 시간 단위는 ms입니다. 「ms/req」는 그 단계 동안 서버 프로세스가 쓴 CPU 시간 ÷ 요청 수입니다(다른 일까지 포함한 상한값).', '- 「못 보낸 반복」은 k6가 VU가 모자라 목표 도착률을 채우지 못한 횟수입니다(dropped_iterations).', '');
  if (r.kinds.length) {
    lines.push('## 요청 종류별', '', '| 종류 | 요청 수 | p50 | p95 | p99 | max | 오류율 | 상태 코드 |', '| --- | --- | --- | --- | --- | --- | --- | --- |');
    for (const k of r.kinds) lines.push(`| ${k.kind} | ${k.requests} | ${fmt(k.p50)} | ${fmt(k.p95)} | ${fmt(k.p99)} | ${fmt(k.max, 0)} | ${pct(k.errorRate)} | ${statusText(k.statuses)} |`);
    lines.push('');
  }
  if (r.checks.length) {
    lines.push('## 확인(check)', '', '| 확인 | 통과 | 실패 |', '| --- | --- | --- |');
    for (const c of r.checks) lines.push(`| ${c.name} | ${c.passes} | ${c.fails} |`);
    lines.push('');
  }
  lines.push('## 그래프', '', '세로 띠는 단계 구간입니다.', '');
  for (const c of charts) lines.push(`### ${c.caption}`, '', `![${c.caption}](charts/${c.name})`, '');
  lines.push('## 파일', '', '- `stages.csv`, `timeseries.csv`(5초 단위), `report.json`: 이 표와 그래프의 원자료', '- `summary.json`, `k6.log`: k6 요약과 실행 로그', '- `raw.csv.gz`: k6 요청 단위 원본(커밋하지 않음)', '');
  return lines.join('\n');
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
