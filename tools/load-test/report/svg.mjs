// 보고서용 SVG 그래프. Apache ECharts를 서버 렌더링(ssr + svg)으로 돌려 정적 SVG 문자열을 만듭니다.
// GitLab 위키·Markdown에서 이미지로 보이도록 흰 배경을 깔고, 그래프 영역 밖으로 나가는 선은 잘라 냅니다.
// 색은 dataviz 기준 팔레트(범주 8색, 고정 순서)와 상태 색(심각·위험)을 씁니다.
import * as echarts from 'echarts';

const W = 880;
const H = 320;
const FONT = "Pretendard, 'Segoe UI', 'Apple SD Gothic Neo', 'Malgun Gothic', sans-serif";
const INK = { primary: '#0b0b0b', secondary: '#52514e', muted: '#8a8984', grid: '#e9e8e4', band: '#f3f2ef' };
// 범주 색: 순서가 색각 이상 구분을 보장하므로 바꾸지 않고, 순환시키지 않습니다(9번째부터는 회색).
const CATEGORICAL = ['#2a78d6', '#eb6834', '#1baf7a', '#eda100', '#e87ba4', '#008300', '#6250d6', '#e34948'];
const OTHER = '#8a8984';
const STATUS = { critical: '#d03b3b', serious: '#ec835a', warning: '#c98500', neutral: '#52514e' };
// 상태 코드는 같은 코드가 어느 보고서에서나 같은 색이 되도록 고정합니다. 실패 계열은 상태 색을 씁니다.
const STATUS_CODE_COLORS = {
  200: CATEGORICAL[0], 304: CATEGORICAL[2], 405: CATEGORICAL[6], 302: CATEGORICAL[3], 401: CATEGORICAL[4], 403: CATEGORICAL[5],
  502: STATUS.serious, 503: STATUS.critical, 504: STATUS.warning, 0: STATUS.neutral,
};
export const statusColor = (code) => STATUS_CODE_COLORS[code];
export const ERROR_COLOR = STATUS.critical;

const mmss = (s) => `${Math.floor(s / 60)}:${String(Math.round(s % 60)).padStart(2, '0')}`;
const num = (v) => {
  const a = Math.abs(v);
  if (a >= 1000) return `${+(v / 1000).toFixed(a >= 10000 ? 0 : 1)}k`;
  if (a >= 10 || v === 0) return `${Math.round(v)}`;
  return `${+v.toFixed(a >= 1 ? 1 : 2)}`;
};

// 가로축 눈금 간격: 6~10칸이 되도록 사람이 읽기 쉬운 초 단위를 고릅니다.
function timeInterval(xMax) {
  for (const s of [1, 2, 5, 10, 15, 30, 60, 120, 180, 300, 600, 900, 1800]) if (xMax / s <= 10) return s;
  return 3600;
}

function render(option) {
  const chart = echarts.init(null, null, { renderer: 'svg', ssr: true, width: W, height: H });
  chart.setOption({ animation: false, backgroundColor: '#ffffff', textStyle: { fontFamily: FONT, color: INK.secondary }, ...option });
  const svg = chart.renderToSVGString();
  chart.dispose();
  return svg + '\n';
}

const title = (text, subtext = '') => ({
  text, subtext, left: 16, top: 10, itemGap: 4,
  textStyle: { fontSize: 14, fontWeight: 600, color: INK.primary, fontFamily: FONT },
  subtextStyle: { fontSize: 11, color: INK.secondary, fontFamily: FONT },
});
const legend = (names) => ({
  show: names.length > 1, data: names, left: 56, bottom: 6, itemWidth: 14, itemHeight: 3, itemGap: 16, icon: 'rect',
  textStyle: { fontSize: 11, color: INK.secondary, fontFamily: FONT },
});
const GRID = { left: 56, right: 24, top: 56, bottom: 72 };

// 단계 구간: 번갈아 옅은 배경, 이름은 구간 폭에 맞춰 줄입니다.
function bandArea(bands, xMax) {
  const plotW = W - GRID.left - GRID.right;
  return bands.map((b, i) => {
    const px = Math.max(0, ((Math.min(b.to, xMax) - b.from) / xMax) * plotW);
    return [
      {
        xAxis: b.from,
        itemStyle: { color: i % 2 === 0 ? INK.band : 'rgba(0,0,0,0)' },
        label: { show: px >= 24, position: 'insideTop', distance: 4, fontSize: 10, color: INK.secondary, width: Math.max(0, px - 6), overflow: 'truncate', formatter: b.label },
      },
      { xAxis: Math.min(b.to, xMax) },
    ];
  });
}

/**
 * 선 그래프(단위는 제목에 적습니다). series: [{name, points:[[x초,y]...], color?}], bands: [{label, from, to}](초),
 * refLine: {y, label}(합격선 같은 기준선), yScale: 'linear' | 'log'(값의 범위가 몇 자릿수에 걸칠 때).
 */
export function lineChart({ title: text, series, bands = [], refLine, yScale = 'linear' }) {
  const log = yScale === 'log';
  const clean = (y) => (y === null || y === undefined || Number.isNaN(y) ? null : log && y <= 0 ? null : y);
  const all = series.flatMap((s) => s.points.map(([x, y]) => [x, clean(y)])).filter(([, y]) => y !== null);
  const xMax = Math.max(1, ...all.map(([x]) => x), ...bands.map((b) => b.to));
  let catIndex = 0;
  const colored = series.map((s) => ({ ...s, color: s.color || (catIndex < CATEGORICAL.length ? CATEGORICAL[catIndex++] : OTHER) }));
  const out = colored.map((s, i) => ({
    name: s.name,
    type: 'line',
    showSymbol: false,
    clip: true,
    connectNulls: false,
    lineStyle: { width: 2, color: s.color },
    itemStyle: { color: s.color },
    data: s.points.map(([x, y]) => [x, clean(y)]),
    z: 3 + i,
  }));
  // 구간·기준선은 보이지 않는 보조 계열에 붙여 데이터 선 아래에 깝니다.
  const marks = { name: '__marks', type: 'line', data: [], silent: true, z: 1 };
  if (bands.length) marks.markArea = { silent: true, data: bandArea(bands, xMax) };
  let yMin;
  if (log) {
    const ys = all.map(([, y]) => y);
    const lo = Math.min(...ys, refLine ? refLine.y : Infinity);
    yMin = ys.length ? Math.pow(10, Math.floor(Math.log10(Math.max(lo, 0.1)))) : 1;
  }
  if (refLine) {
    marks.markLine = {
      silent: true, symbol: 'none',
      lineStyle: { color: STATUS.critical, type: [6, 4], width: 1.5 },
      label: { position: 'insideStartTop', formatter: refLine.label, fontSize: 10, color: STATUS.critical, fontFamily: FONT },
      data: [{ yAxis: refLine.y }],
    };
  }
  return render({
    title: title(text, log ? '세로축은 로그 눈금(10배마다 같은 간격)' : ''),
    legend: legend(colored.map((s) => s.name)),
    grid: GRID,
    xAxis: {
      type: 'value', min: 0, max: Math.ceil(xMax), interval: timeInterval(xMax),
      name: '경과 시간 (분:초)', nameLocation: 'middle', nameGap: 28, nameTextStyle: { fontSize: 11, color: INK.secondary },
      axisLine: { lineStyle: { color: INK.muted } }, axisTick: { show: false },
      axisLabel: { formatter: (v) => mmss(v), color: INK.secondary, fontSize: 11, hideOverlap: true, showMaxLabel: false },
      splitLine: { show: false },
    },
    yAxis: {
      type: log ? 'log' : 'value', logBase: 10, min: log ? yMin : 0,
      boundaryGap: log ? undefined : [0, '15%'],
      axisLine: { show: false }, axisTick: { show: false },
      axisLabel: { formatter: (v) => num(v), color: INK.secondary, fontSize: 11 },
      splitLine: { lineStyle: { color: INK.grid } },
    },
    series: [marks, ...out],
  });
}

/** 막대 그래프. items: [{label, value, bad}] — bad는 합격선을 넘기거나 오류율 1% 이상인 단계(상태 색 + 범례). */
export function barChart({ title: text, items, refLine }) {
  const hasBad = items.some((i) => i.bad);
  const data = items.map((it) => ({
    value: it.value || 0,
    itemStyle: { color: it.bad ? STATUS.critical : CATEGORICAL[0], borderRadius: [4, 4, 0, 0] },
  }));
  const series = [{
    name: '단계별 p95', type: 'bar', barMaxWidth: 40, data,
    label: { show: true, position: 'top', formatter: (p) => num(p.value), color: INK.primary, fontSize: 11 },
  }];
  if (refLine) {
    series[0].markLine = {
      silent: true, symbol: 'none',
      lineStyle: { color: STATUS.critical, type: [6, 4], width: 1.5 },
      label: { position: 'insideStartTop', formatter: refLine.label, fontSize: 10, color: STATUS.critical },
      data: [{ yAxis: refLine.y }],
    };
  }
  return render({
    title: title(text),
    legend: { show: hasBad, data: [], left: 56, bottom: 6 },
    graphic: hasBad ? [
      { type: 'rect', left: 56, bottom: 10, shape: { width: 12, height: 8 }, style: { fill: CATEGORICAL[0] } },
      { type: 'text', left: 72, bottom: 8, style: { text: '합격', fontSize: 11, fill: INK.secondary, font: `11px ${FONT}` } },
      { type: 'rect', left: 116, bottom: 10, shape: { width: 12, height: 8 }, style: { fill: STATUS.critical } },
      { type: 'text', left: 132, bottom: 8, style: { text: 'p95 500ms 초과 또는 오류율 1% 이상', fontSize: 11, fill: INK.secondary, font: `11px ${FONT}` } },
    ] : [],
    grid: { ...GRID, bottom: 64 },
    xAxis: {
      type: 'category', data: items.map((i) => i.label),
      axisLine: { lineStyle: { color: INK.muted } }, axisTick: { show: false },
      axisLabel: { color: INK.secondary, fontSize: 10, interval: 0, width: Math.max(40, (W - GRID.left - GRID.right) / items.length - 8), overflow: 'truncate' },
    },
    yAxis: {
      type: 'value', min: 0,
      axisLine: { show: false }, axisTick: { show: false },
      axisLabel: { formatter: (v) => num(v), color: INK.secondary, fontSize: 11 },
      splitLine: { lineStyle: { color: INK.grid } },
    },
    series,
  });
}
