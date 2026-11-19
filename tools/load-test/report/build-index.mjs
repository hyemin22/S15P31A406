#!/usr/bin/env node
// 한 번의 측정(results/<RUN_ID>/) 안의 시나리오 결과(report.json)를 모아 한 페이지 HTML(index.html)과 요약 Markdown(index.md)을 만듭니다.
// 측정 해석·발견 사항은 <RUN_ID>/notes.json에 사람이 적습니다(형식은 아래 readNotes 참고).
//   node tools/load-test/report/build-index.mjs <측정 폴더>
// HTML은 외부 자원 없이 한 파일로 열립니다. 그래프는 build-report.mjs가 ECharts로 만든 charts/*.svg를 그대로 넣습니다.
import fs from 'node:fs';
import path from 'node:path';

const runDir = process.argv[2];
if (!runDir) {
  console.error('사용: node build-index.mjs <측정 폴더>');
  process.exit(2);
}

// notes.json: { title, environment, summary: [문단], findings: [{level:'critical'|'warning'|'info'|'good', title, body}],
//               scenarios: { "ST-01": "해석 문단" }, prediction: [{scenario, predicted, measured, verdict}] }
const notes = fs.existsSync(path.join(runDir, 'notes.json')) ? JSON.parse(fs.readFileSync(path.join(runDir, 'notes.json'), 'utf8')) : {};
// 시나리오 그래프(charts/*.svg)를 페이지에 넣습니다. 한 페이지에 여러 SVG가 들어가므로 clipPath id·클래스 접두사를 그림마다 바꿉니다.
let figureNo = 0;
const FIGURES = [['latency.svg', '응답 시간'], ['throughput.svg', '처리량과 실패 요청'], ['status.svg', '상태 코드'], ['server-cpu.svg', '서버 CPU'], ['server-mem.svg', '서버 메모리']];
function figures(dir) {
  return FIGURES.filter(([file]) => fs.existsSync(path.join(dir, 'charts', file))).map(([file, caption]) => {
    const prefix = 'f' + figureNo++ + '-';
    const svg = fs.readFileSync(path.join(dir, 'charts', file), 'utf8').replace(/zrd+-/g, prefix).replace(/<svg width="d+" height="d+"/, '<svg class="chart" role="img" aria-label="' + caption + '"');
    return { caption, svg };
  });
}
const scenarios = fs
  .readdirSync(runDir, { withFileTypes: true })
  .filter((d) => d.isDirectory() && fs.existsSync(path.join(runDir, d.name, 'report.json')))
  .map((d) => {
    const r = JSON.parse(fs.readFileSync(path.join(runDir, d.name, 'report.json'), 'utf8'));
    return {
      id: d.name,
      meta: r.meta,
      durationSec: r.durationSec,
      stages: r.stages,
      kinds: r.kinds,
      checks: r.checks,
      bands: r.bands,
      figures: figures(path.join(runDir, d.name)),
    };
  })
  .sort((a, b) => a.id.localeCompare(b.id));

const data = { runId: path.basename(path.resolve(runDir)), notes, scenarios, generatedAt: new Date().toISOString() };
const esc = (s) => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');

// ---- index.md ----
const md = [];
md.push(`# ${notes.title || `스트레스 테스트 ${data.runId}`}`, '');
if (notes.environment) md.push(`- 환경: ${notes.environment}`);
md.push(`- 측정: \`${data.runId}\` · 생성 ${data.generatedAt}`, '');
for (const p of notes.summary || []) md.push(p, '');
if (notes.findings?.length) {
  md.push('## 발견 사항', '');
  for (const f of notes.findings) md.push(`- **[${{ critical: '심각', warning: '주의', info: '참고', good: '양호' }[f.level] || f.level}] ${f.title}**: ${f.body}`);
  md.push('');
}
if (notes.prediction?.length) {
  md.push('## 예측과 실측', '', '| 시나리오 | 예측 | 실측 | 판단 |', '| --- | --- | --- | --- |');
  for (const p of notes.prediction) md.push(`| ${p.scenario} | ${p.predicted} | ${p.measured} | ${p.verdict} |`);
  md.push('');
}
md.push('## 시나리오', '');
for (const s of scenarios) {
  md.push(`### [${s.id} ${s.meta.title || ''}](${s.id}/report.md)`, '');
  if (notes.scenarios?.[s.id]) md.push(notes.scenarios[s.id], '');
  md.push(`![${s.id} 응답 시간](${s.id}/charts/latency.svg)`, '');
}
fs.writeFileSync(path.join(runDir, 'index.md'), md.join('\n'));

// ---- index.html ----
const html = `<title>${esc(notes.title || 'GSCode 스트레스 테스트 결과')}</title>
<meta name="claude:viewport-fit-sides" content="cover">
<style>
/* 레이아웃: 한 열 보고서. 요약(발견 사항) → 예측 대비 → 시나리오별 표·그래프. 색은 GSC X 토큰(주색 청록, 의미색 분리). */
:root {
  --bg: #f6f7f9; --surface: #ffffff; --line: #e3e6eb; --grid: #edf0f3;
  --fg: #1a1a1a; --fg-2: #5b6170; --fg-3: #8a909c;
  --primary: #12a3ab; --primary-tint: #e7f6f7;
  --s1: #12a3ab; --s2: #d97706; --s3: #6d5bd0; --s4: #327fd6;
  --critical: #dd0404; --critical-tint: #fff2f2; --warning: #b07700; --warning-tint: #fffbee;
  --good: #0a8342; --good-tint: #e9f7ef; --info: #327fd6; --info-tint: #e8f2ff;
  --band: #f1f4f7;
  --font: Pretendard, "Pretendard Variable", "Apple SD Gothic Neo", "Malgun Gothic", system-ui, sans-serif;
  --mono: ui-monospace, "SF Mono", Consolas, monospace;
}
@media (prefers-color-scheme: dark) { :root:not([data-theme="light"]) {
  --bg: #111417; --surface: #191d21; --line: #2b3137; --grid: #23292e;
  --fg: #eceff2; --fg-2: #a9b0ba; --fg-3: #7d8590;
  --primary: #3cc4cb; --primary-tint: #12363a;
  --s1: #3cc4cb; --s2: #f0a43a; --s3: #a297f0; --s4: #6aa8ef;
  --critical: #ff6b6b; --critical-tint: #3a1d1d; --warning: #f0c04a; --warning-tint: #362d14;
  --good: #4fcf88; --good-tint: #153324; --info: #6aa8ef; --info-tint: #182a40;
  --band: #1e2328; color-scheme: dark } }
:root[data-theme="dark"] {
  --bg: #111417; --surface: #191d21; --line: #2b3137; --grid: #23292e;
  --fg: #eceff2; --fg-2: #a9b0ba; --fg-3: #7d8590;
  --primary: #3cc4cb; --primary-tint: #12363a;
  --s1: #3cc4cb; --s2: #f0a43a; --s3: #a297f0; --s4: #6aa8ef;
  --critical: #ff6b6b; --critical-tint: #3a1d1d; --warning: #f0c04a; --warning-tint: #362d14;
  --good: #4fcf88; --good-tint: #153324; --info: #6aa8ef; --info-tint: #182a40;
  --band: #1e2328; color-scheme: dark }
* { box-sizing: border-box }
body { background: var(--bg); color: var(--fg); font-family: var(--font); font-size: 15px; line-height: 1.6;
  padding-left: max(16px, env(safe-area-inset-left, 0px)); padding-right: max(16px, env(safe-area-inset-right, 0px)); padding-block: 32px 64px }
main { max-width: 1040px; margin: 0 auto; display: grid; gap: 32px }
h1, h2, h3 { text-wrap: balance; margin: 0; line-height: 1.3 }
h1 { font-size: 28px; font-weight: 700 }
h2 { font-size: 20px; font-weight: 700 }
h3 { font-size: 16px; font-weight: 600 }
p { margin: 0; max-width: 68ch }
.eyebrow { font-size: 12px; letter-spacing: .06em; color: var(--primary); font-weight: 600 }
.meta { color: var(--fg-2); font-size: 13px; display: flex; flex-wrap: wrap; gap: 4px 16px }
header { display: grid; gap: 8px }
.summary { display: grid; gap: 10px }
section { display: grid; gap: 14px; min-width: 0 }
.findings { display: grid; gap: 10px }
.finding { background: var(--surface); border: 1px solid var(--line); border-left: 4px solid var(--c); border-radius: 6px; padding: 12px 16px; display: grid; gap: 4px }
.finding[data-level="critical"] { --c: var(--critical) } .finding[data-level="warning"] { --c: var(--warning) }
.finding[data-level="info"] { --c: var(--info) } .finding[data-level="good"] { --c: var(--good) }
.chip { display: inline-block; font-size: 11px; font-weight: 600; padding: 1px 8px; border-radius: 999px; margin-right: 8px; vertical-align: 1px }
.chip.critical { color: var(--critical); background: var(--critical-tint) } .chip.warning { color: var(--warning); background: var(--warning-tint) }
.chip.info { color: var(--info); background: var(--info-tint) } .chip.good { color: var(--good); background: var(--good-tint) }
.finding p { color: var(--fg-2); font-size: 14px }
.table-wrap { overflow-x: auto; background: var(--surface); border: 1px solid var(--line); border-radius: 6px }
table { border-collapse: collapse; width: 100%; font-size: 13px; font-variant-numeric: tabular-nums }
th, td { padding: 7px 10px; border-bottom: 1px solid var(--line); text-align: right; white-space: nowrap }
th { color: var(--fg-2); font-weight: 600; background: var(--bg); position: sticky; top: 0 }
td:first-child, th:first-child, td.l, th.l { text-align: left }
tr:last-child td { border-bottom: 0 }
#prediction th, #prediction td { white-space: normal; min-width: 7em }
td.bad { color: var(--critical); font-weight: 600 } td.ok { color: var(--good) }
.scenario { background: var(--surface); border: 1px solid var(--line); border-radius: 8px; padding: 20px; display: grid; gap: 14px; min-width: 0 }
.scenario .table-wrap { border-radius: 4px }
.scenario-head { display: flex; flex-wrap: wrap; align-items: baseline; gap: 4px 12px }
.scenario-head .id { font-family: var(--mono); color: var(--primary); font-weight: 600 }
.note { color: var(--fg-2); font-size: 14px }
.charts { display: grid; gap: 16px }
figure { margin: 0; min-width: 0; display: grid; gap: 4px }
figcaption { font-size: 12px; color: var(--fg-2); font-weight: 600 }
svg.chart { width: 100%; height: auto; display: block; border: 1px solid var(--line); border-radius: 6px; background: #fff }
footer { color: var(--fg-3); font-size: 12px }
code { font-family: var(--mono); font-size: .92em }
</style>
<main>
  <header>
    <div class="eyebrow">S15P31A406-580 · 서버 스트레스 테스트</div>
    <h1>${esc(notes.title || 'GSCode 스트레스 테스트 결과')}</h1>
    <div class="meta"><span>측정 <code>${esc(data.runId)}</code></span>${notes.environment ? `<span>${esc(notes.environment)}</span>` : ''}<span>k6 1.3.0</span></div>
  </header>
  <div class="summary" id="summary"></div>
  <section id="findings-section"><h2>발견 사항</h2><div class="findings" id="findings"></div></section>
  <section id="prediction-section"><h2>예측과 실측</h2><div class="table-wrap"><table id="prediction"></table></div></section>
  <section><h2>시나리오별 결과</h2><div id="scenarios" style="display:grid;gap:16px"></div></section>
  <footer>tools/load-test/report/build-index.mjs로 생성 · ${esc(data.generatedAt)}. 원자료는 저장소 <code>docs/wiki/02-architecture/stress-test-results/${esc(data.runId)}/</code>에 있습니다.</footer>
</main>
<script>
const DATA = ${JSON.stringify(data).replace(/</g, '\\u003c')};
const LEVEL = { critical: '심각', warning: '주의', info: '참고', good: '양호' };
const $ = (id) => document.getElementById(id);
const esc = (s) => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const f = (v, d = 1) => (v === null || v === undefined || Number.isNaN(v) ? '—' : Number(v).toLocaleString('ko-KR', { minimumFractionDigits: d, maximumFractionDigits: d }));
const statusText = (s) => Object.entries(s || {}).sort((a, b) => b[1] - a[1]).map(([k, v]) => k + '×' + v.toLocaleString('ko-KR')).join(' ');
const n = DATA.notes;

$('summary').innerHTML = (n.summary || []).map((p) => '<p>' + p + '</p>').join('');
if (n.findings && n.findings.length) {
  $('findings').innerHTML = n.findings.map((x) => '<div class="finding" data-level="' + esc(x.level) + '"><h3><span class="chip ' + esc(x.level) + '">' + (LEVEL[x.level] || esc(x.level)) + '</span>' + esc(x.title) + '</h3><p>' + x.body + '</p></div>').join('');
} else $('findings-section').hidden = true;
if (n.prediction && n.prediction.length) {
  $('prediction').innerHTML = '<thead><tr><th class="l">시나리오</th><th class="l">예측</th><th class="l">실측</th><th class="l">판단</th></tr></thead><tbody>' +
    n.prediction.map((p) => '<tr><td class="l">' + esc(p.scenario) + '</td><td class="l">' + esc(p.predicted) + '</td><td class="l">' + esc(p.measured) + '</td><td class="l">' + esc(p.verdict) + '</td></tr>').join('') + '</tbody>';
} else $('prediction-section').hidden = true;

$('scenarios').innerHTML = DATA.scenarios.map((sc) => {
  const servers = [...new Set(sc.stages.flatMap((s) => Object.keys(s.server || {})))];
  const head = '<tr><th class="l">단계</th><th>실제 req/s</th><th>요청 수</th><th>p50</th><th>p95</th><th>p99</th><th>오류율</th><th class="l">상태 코드</th>' + servers.map((x) => '<th>' + esc(x) + ' CPU</th><th>' + esc(x) + ' ms/req</th>').join('') + '</tr>';
  const rows = sc.stages.map((s) => '<tr><td>' + esc(s.stage) + '</td><td>' + f(s.rps) + '</td><td>' + s.requests.toLocaleString('ko-KR') + '</td><td>' + f(s.p50) + '</td><td class="' + (s.p95 > 500 ? 'bad' : '') + '">' + f(s.p95) + '</td><td>' + f(s.p99) + '</td><td class="' + (s.errorRate >= 0.01 ? 'bad' : '') + '">' + f(s.errorRate * 100, 2) + '%</td><td class="l">' + statusText(s.statuses) + '</td>' +
    servers.map((x) => (s.server && s.server[x] ? '<td>' + f(s.server[x].cores, 2) + '</td><td>' + f(s.server[x].cpuMsPerReq, 2) + '</td>' : '<td>—</td><td>—</td>')).join('') + '</tr>').join('');
  const charts = sc.figures.map((g) => '<figure>' + g.svg + '</figure>');
  const kinds = sc.kinds.length > 1 ? '<div class="table-wrap"><table><thead><tr><th class="l">요청 종류</th><th>요청 수</th><th>p50</th><th>p95</th><th>p99</th><th>오류율</th><th class="l">상태 코드</th></tr></thead><tbody>' +
    sc.kinds.map((k) => '<tr><td>' + esc(k.kind) + '</td><td>' + k.requests.toLocaleString('ko-KR') + '</td><td>' + f(k.p50) + '</td><td>' + f(k.p95) + '</td><td>' + f(k.p99) + '</td><td>' + f(k.errorRate * 100, 2) + '%</td><td class="l">' + statusText(k.statuses) + '</td></tr>').join('') + '</tbody></table></div>' : '';
  return '<article class="scenario"><div class="scenario-head"><span class="id">' + esc(sc.id) + '</span><h3>' + esc(sc.meta.title || '') + '</h3><span class="meta">' + esc(sc.meta.model || '') + ' · ' + f(sc.durationSec / 60, 1) + '분' + (sc.meta.host ? ' · ' + esc(sc.meta.host) : '') + '</span></div>' +
    (n.scenarios && n.scenarios[sc.id] ? '<p class="note">' + n.scenarios[sc.id] + '</p>' : '') +
    '<div class="table-wrap"><table><thead>' + head + '</thead><tbody>' + rows + '</tbody></table></div>' + kinds +
    // 스모크처럼 30초도 안 되는 실행은 시계열이 한두 점이라 그래프를 그리지 않습니다.
    (sc.durationSec >= 30 ? '<div class="charts">' + charts.join('') + '</div>' : '') + '</article>';
}).join('');
</script>
`;
fs.writeFileSync(path.join(runDir, 'index.html'), html);
console.log(`요약: ${path.join(runDir, 'index.md')}, ${path.join(runDir, 'index.html')}`);
