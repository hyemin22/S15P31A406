// 보고서용 SVG 그래프(의존성 없음). GitLab 위키·Markdown에서 이미지로 보이도록 흰 배경을 깔고 글꼴은 시스템 글꼴을 씁니다.
const W = 880;
const H = 300;
const PAD = { l: 64, r: 16, t: 36, b: 56 };
// 구분되는 색(색각 이상에서도 구분되는 순서). 오류 계열은 빨강으로 고정합니다.
const PALETTE = ['#2563eb', '#d97706', '#059669', '#7c3aed', '#0891b2', '#db2777', '#65a30d', '#475569'];
const ERROR = '#dc2626';
const esc = (s) => String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');

function niceMax(v) {
  if (!(v > 0)) return 1;
  const exp = Math.pow(10, Math.floor(Math.log10(v)));
  for (const m of [1, 1.2, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10]) if (m * exp >= v) return m * exp;
  return 10 * exp;
}

function ticks(max, n = 5) {
  return Array.from({ length: n + 1 }, (_, i) => (max * i) / n);
}

const num = (v) => (Math.abs(v) >= 1000 ? `${+(v / 1000).toFixed(1)}k` : `${+v.toFixed(v < 10 ? 2 : 0)}`);
const mmss = (s) => `${Math.floor(s / 60)}:${String(Math.round(s % 60)).padStart(2, '0')}`;

function frame(title, body) {
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${W} ${H}" width="${W}" height="${H}" font-family="Pretendard, 'Segoe UI', 'Apple SD Gothic Neo', sans-serif" font-size="12">
<rect width="${W}" height="${H}" fill="#ffffff"/>
<text x="${PAD.l}" y="22" font-size="14" font-weight="600" fill="#111827">${esc(title)}</text>
${body}
</svg>
`;
}

/**
 * 선 그래프. series: [{name, points:[[x,y]...], color?:'error'|hex}], bands: [{label, from, to}] (x 단위 초),
 * refLine: {y, label} — 합격선 같은 기준선.
 */
export function lineChart({ title, yLabel, series, bands = [], refLine }) {
  const all = series.flatMap((s) => s.points).filter(([, y]) => y !== null && y !== undefined && !Number.isNaN(y));
  const xMax = Math.max(1, ...all.map(([x]) => x), ...bands.map((b) => b.to));
  let yRaw = Math.max(0, ...all.map(([, y]) => y));
  if (refLine && refLine.y > yRaw * 0.2 && refLine.y < yRaw * 3) yRaw = Math.max(yRaw, refLine.y);
  const yMax = niceMax(yRaw);
  const iw = W - PAD.l - PAD.r;
  const ih = H - PAD.t - PAD.b;
  const X = (x) => PAD.l + (x / xMax) * iw;
  const Y = (y) => PAD.t + ih - (Math.min(y, yMax) / yMax) * ih;
  const parts = [];
  bands.forEach((b, i) => {
    if (i % 2 === 0) parts.push(`<rect x="${X(b.from)}" y="${PAD.t}" width="${Math.max(0, X(b.to) - X(b.from))}" height="${ih}" fill="#f1f5f9"/>`);
    parts.push(`<text x="${(X(b.from) + X(b.to)) / 2}" y="${PAD.t + 12}" text-anchor="middle" font-size="10" fill="#64748b">${esc(b.label)}</text>`);
  });
  for (const t of ticks(yMax)) {
    parts.push(`<line x1="${PAD.l}" x2="${W - PAD.r}" y1="${Y(t)}" y2="${Y(t)}" stroke="#e5e7eb"/>`);
    parts.push(`<text x="${PAD.l - 6}" y="${Y(t) + 4}" text-anchor="end" fill="#6b7280">${num(t)}</text>`);
  }
  for (const t of ticks(xMax, 8)) parts.push(`<text x="${X(t)}" y="${H - PAD.b + 16}" text-anchor="middle" fill="#6b7280">${mmss(t)}</text>`);
  parts.push(`<text x="${PAD.l + iw / 2}" y="${H - PAD.b + 32}" text-anchor="middle" fill="#6b7280">경과 시간 (분:초)</text>`);
  parts.push(`<text transform="translate(14 ${PAD.t + ih / 2}) rotate(-90)" text-anchor="middle" fill="#6b7280">${esc(yLabel)}</text>`);
  if (refLine && refLine.y <= yMax) {
    parts.push(`<line x1="${PAD.l}" x2="${W - PAD.r}" y1="${Y(refLine.y)}" y2="${Y(refLine.y)}" stroke="${ERROR}" stroke-dasharray="6 4"/>`);
    parts.push(`<text x="${W - PAD.r - 4}" y="${Y(refLine.y) - 4}" text-anchor="end" font-size="10" fill="${ERROR}">${esc(refLine.label)}</text>`);
  }
  let colorIndex = 0;
  const legend = [];
  for (const s of series) {
    const color = s.color === 'error' ? ERROR : s.color || PALETTE[colorIndex++ % PALETTE.length];
    const pts = s.points.filter(([, y]) => y !== null && y !== undefined && !Number.isNaN(y));
    if (!pts.length) continue;
    parts.push(`<polyline fill="none" stroke="${color}" stroke-width="1.6" stroke-linejoin="round" points="${pts.map(([x, y]) => `${X(x).toFixed(1)},${Y(y).toFixed(1)}`).join(' ')}"/>`);
    legend.push({ name: s.name, color });
  }
  let lx = PAD.l;
  for (const l of legend) {
    parts.push(`<rect x="${lx}" y="${H - 16}" width="10" height="10" fill="${l.color}"/><text x="${lx + 14}" y="${H - 7}" fill="#374151">${esc(l.name)}</text>`);
    lx += 24 + l.name.length * 8;
  }
  return frame(title, parts.join('\n'));
}

/** 막대 그래프. items: [{label, value, bad}] — bad는 합격선을 넘긴 단계(빨강). */
export function barChart({ title, items, refLine }) {
  const vals = items.map((i) => i.value || 0);
  const yMax = niceMax(Math.max(...vals, refLine ? refLine.y : 0));
  const iw = W - PAD.l - PAD.r;
  const ih = H - PAD.t - PAD.b;
  const bw = iw / items.length;
  const Y = (y) => PAD.t + ih - (Math.min(y, yMax) / yMax) * ih;
  const parts = [];
  for (const t of ticks(yMax)) {
    parts.push(`<line x1="${PAD.l}" x2="${W - PAD.r}" y1="${Y(t)}" y2="${Y(t)}" stroke="#e5e7eb"/>`);
    parts.push(`<text x="${PAD.l - 6}" y="${Y(t) + 4}" text-anchor="end" fill="#6b7280">${num(t)}</text>`);
  }
  items.forEach((it, i) => {
    const x = PAD.l + i * bw + bw * 0.15;
    const v = it.value || 0;
    parts.push(`<rect x="${x}" y="${Y(v)}" width="${bw * 0.7}" height="${PAD.t + ih - Y(v)}" fill="${it.bad ? ERROR : PALETTE[0]}"/>`);
    parts.push(`<text x="${x + bw * 0.35}" y="${Y(v) - 4}" text-anchor="middle" fill="#111827">${num(v)}</text>`);
    parts.push(`<text x="${x + bw * 0.35}" y="${H - PAD.b + 16}" text-anchor="middle" font-size="10" fill="#6b7280">${esc(it.label)}</text>`);
  });
  if (refLine) {
    parts.push(`<line x1="${PAD.l}" x2="${W - PAD.r}" y1="${Y(refLine.y)}" y2="${Y(refLine.y)}" stroke="${ERROR}" stroke-dasharray="6 4"/>`);
    parts.push(`<text x="${W - PAD.r - 4}" y="${Y(refLine.y) - 4}" text-anchor="end" font-size="10" fill="${ERROR}">${esc(refLine.label)}</text>`);
  }
  return frame(title, parts.join('\n'));
}
