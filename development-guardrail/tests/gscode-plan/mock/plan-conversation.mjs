// Dependency-free Mock driver for the conversational gscode-plan flow.
// Plays the Agent side of skills/gscode-plan with scripted user answers so the question order, message format
// (references/response-style.md), Mock MCP calls (mock/server.mjs), the HTML screen preview and the creation gate can be
// tested without Claude. It calls create_project only when scenario.execute_creation is set, the user approved creation and
// the request is still inside what they approved; it never connects to a real GSCode platform, GitLab or RDS.
// The Desktop preview pane cannot be driven from here: scenario.host_preview says what the host would do
// ('auto' = the pane opens the page, 'none' = no such tool, 'fail' = the tool errors) and the driver records it.
// scenario.known holds what the Agent already understood from the request (never asked again);
// scenario.data_scenario picks the Mock search_data_sources answer (pending/approved/approved-write/none/forbidden/unavailable);
// scenario.create_scenario / validation_shape pick the Mock create_project validation rules and error shape (mock/server.mjs).
//
//   node mock/plan-conversation.mjs <scenario.json>   -> prints the run result as JSON
import fs from 'node:fs';
import path from 'node:path';
import { spawn, spawnSync } from 'node:child_process';
import readline from 'node:readline';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';
import { planFixRound } from './create-validation.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
// The skill ships in the GSCode plugin; this test kit lives in development-guardrail/tests/gscode-plan.
const SKILL = path.join(ROOT, '../../plugins/gscode/skills/gscode-plan');
export const PREVIEW_SCRIPT = path.join(SKILL, 'scripts/preview.ps1');
const PLANNING_STAGES = 5;
const HEADER = '**GSCode · 서비스 기획**';
const CREATE_HEADER = '**GSCode · 프로젝트 만들기**';
const NO_PREFERENCE = '[No preference]';
const ALL_FEATURES = ['kpi', 'trend', 'departments', 'table'];
const LOOKUP_ACCESS = { none: 'NOT_FOUND', forbidden: 'FORBIDDEN', unavailable: 'UNAVAILABLE' };
const MAX_CREATE_ATTEMPTS = 3;   // create_project calls per approval session, fixes included
const MAX_STATUS_CHECKS = 3;     // get_project_creation_status calls after CREATING (contract: limit is OPEN)

export function loadFlow() {
 return JSON.parse(fs.readFileSync(path.join(SKILL, 'references/question-flow.json'), 'utf8'));
}

export function createSession(facts = {}, known = {}) {
 const flow = loadFlow();
 const s = { flow, msg: flow.messages, facts: { mock: true, platform_ready: false, host_preview: 'auto', ...facts }, decisions: {}, known: { ...known }, implied: new Set(), lookup: null, shown: new Set(), asked: [], transcript: [], lastStage: null, notices: [], previewLine: null, preview: null };
 applyKnown(s);
 return s;
}

// Values the request already answered are recorded up front, so their questions are skipped like any answered one.
function applyKnown(s, only = null) {
 for (const [f, v] of Object.entries(s.known)) if (!only || only.includes(f)) s.decisions[f] = Array.isArray(v) ? [...v] : v;
}

// '+x' adds x to a list; a plain value is recorded only when the field is still open.
function applyImplies(s, implies) {
 for (const [f, v] of Object.entries(implies || {})) {
  const list = Array.isArray(s.decisions[f]) ? s.decisions[f] : [];
  if (typeof v === 'string' && v.startsWith('+')) {
   if (list.includes(v.slice(1))) continue;
   s.decisions[f] = [...list, v.slice(1)];
  } else if (!(f in s.decisions)) s.decisions[f] = v;
  else continue;
  s.implied.add(f);
 }
}

function evalWhen(when, s) {
 if (!when) return true;
 if (when.all) return when.all.every(w => evalWhen(w, s));
 if (when.any) return when.any.some(w => evalWhen(w, s));
 if (when.not) return !evalWhen(when.not, s);
 const v = when.fact !== undefined ? s.facts[when.fact] : s.decisions[when.field];
 if ('equals' in when) return v === when.equals;
 if ('in' in when) return when.in.includes(v);
 if ('includes' in when) return Array.isArray(v) && v.includes(when.includes);
 if ('includesAny' in when) return Array.isArray(v) && when.includesAny.some(x => v.includes(x));
 if ('hasOtherThan' in when) return Array.isArray(v) && v.some(x => x !== when.hasOtherThan);
 return false;
}

function isDone(step, s) {
 if (step.type === 'preview') return s.shown.has(step.id);
 return step.field in s.decisions;
}

// The next step to run, or null when the planning conversation is over.
export function nextStep(s) {
 if (s.decisions.similar_app_decision && s.decisions.similar_app_decision !== 'new') return null;   // reuse/review/extend leave the new-app flow
 for (const step of s.flow.steps) {
  if (isDone(step, s) || !evalWhen(step.when, s)) continue;
  if (step.stage === 'create' && !creationGate(s).can_ask_approval) return null;
  if (step.id === 'feature_examples' && s.facts.skip_feature_examples) { s.shown.add(step.id); continue; }
  return step;
 }
 return null;
}

const stageOf = (s, id) => s.flow.stages.find(x => x.id === id);
function stageLine(s, step) {
 if (step.stage === 'create') return CREATE_HEADER;
 const i = s.flow.stages.findIndex(x => x.id === step.stage);
 return `${HEADER} · ${stageOf(s, step.stage).name} (${i + 1}/${PLANNING_STAGES})`;
}

function labelOf(s, field, value) {
 const step = s.flow.steps.find(x => x.type === 'question' && x.field === field);
 const note = s.decisions[`${field}_note`];
 if (step?.other && value === step.other.value && note && !step.options.some(o => o.value === value)) return note;
 const opt = step?.options.find(o => o.value === value);
 if (opt && !opt.label.includes('{')) return opt.label;
 return step?.extraLabels?.[value] ?? String(value);
}
function labels(s, field) {
 const v = s.decisions[field];
 return Array.isArray(v) ? v.map(x => labelOf(s, field, x)).join(', ') : labelOf(s, field, v);
}
const has = (s, field) => s.decisions[field] !== undefined;

function soFar(s) {
 const d = s.decisions, parts = [];
 if (d.similar_app_decision) parts.push(labelOf(s, 'similar_app_decision', d.similar_app_decision));
 if (d.features) parts.push(labels(s, 'features'));
 if (d.design_choice) parts.push(labelOf(s, 'design_choice', d.design_choice));
 if (d.data_sources_requested) parts.push(labels(s, 'data_sources_requested'));
 if (d.data_operation) parts.push(labelOf(s, 'data_operation', d.data_operation));
 if (d.data_scope_requested) parts.push(labelOf(s, 'data_scope_requested', d.data_scope_requested));
 return parts.join(' · ');
}

const DATA_NEXT = '선택하시면 자료에 대해 이어서 여쭤볼게요.';
const NEXT = {
 similar_app: '선택하시면 필요한 화면 기능을 여쭤볼게요.',
 similar_retry: '선택하시면 다음 단계로 넘어갈게요.',
 features: '선택하시면 고르신 기능으로 디자인 시안을 보여 드릴게요.',
 design: '선택하시면 사용할 자료를 여쭤볼게요.',
 data_sources: '선택하시면 자료를 어떻게 쓸지 필요한 것만 더 여쭤볼게요.',
 data_operation: '선택하시면 자료 이용 범위를 여쭤볼게요.',
 data_scope: '선택하시면 기획 마무리 단계로 넘어갈게요.',
 scope_designated: '선택하시면 앱 이름을 정할게요.',
 project_name: '선택하시면 지금까지의 기획을 정리해 보여 드릴게요.',
 plan_confirm: '프로젝트를 만들 때 필요한 회사 확인은 GSCode가 따로 챙겨요.',
 revise_target: '선택하신 부분만 다시 여쭤볼게요.',
 visibility: '선택하시면 마지막으로 만들기 여부를 확인할게요.',
 create_approval: '선택하시면 회사 개발 플랫폼에 생성을 요청할게요.',
 fix_name: '선택하시면 바뀐 내용을 한 번 더 확인할게요.',
 fix_visibility: '선택하시면 바뀐 내용을 한 번 더 확인할게요.',
 create_reapproval: '선택하시면 회사 개발 플랫폼에 다시 요청할게요.',
};

function fillOptions(s, step) {
 if (!step.dynamicOptions) return step.options;
 if (step.id === 'project_name') {
  const [a, b] = s.facts.name_suggestions || [];
  if (!a || !b) throw new Error('project_name needs two name_suggestions');
  return step.options.map((o, i) => ({ ...o, label: [a, b][i], value: [a, b][i] }));
 }
 if (step.id === 'visibility') {
  const allowed = s.facts.allowed_visibility || [];
  if (allowed.length < 2) throw new Error('visibility question needs at least two allowed values');
  return allowed.slice(0, 4).map(v => ({ label: v.label, value: v.value, description: '플랫폼이 허용한 공개 범위입니다.' }));
 }
 if (step.id === 'fix_name') {
  const [a, b] = s.facts.fix_name_suggestions || [];
  if (!a || !b) throw new Error('fix_name needs two fix_name_suggestions');
  return step.options.map((o, i) => ({ ...o, label: [a, b][i], value: [a, b][i] }));
 }
 if (step.id === 'fix_visibility') {
  const [tpl, stop] = step.options;
  return [...s.pendingFix.allowed_values.slice(0, 3).map(v => ({ ...tpl, label: visibilityLabel(s, v), value: v })), stop];
 }
 return step.options;
}

function scopeLabel(s) {
 const d = s.decisions;
 let v = labelOf(s, 'data_scope_requested', d.data_scope_requested);
 if (d.data_scope_requested === 'designated_users' && d.scope_designated) v += ` (${labels(s, 'scope_designated')})`;
 return v + (d.data_scope_requested === 'undecided' ? '' : ' (승인 요청 예정)');
}
function sourcesLabel(s) {
 const d = s.decisions;
 return [labels(s, 'data_sources_requested'), d.data_operation && labelOf(s, 'data_operation', d.data_operation)].filter(Boolean).join(' · ');
}

// response-style.md 5.5: what the user decided, in five plain rows.
export function completionRows(s) {
 const d = s.decisions, rows = [];
 if (d.project_display_name) rows.push(['서비스 이름', d.project_display_name]);
 if (d.features) rows.push(['기능', labels(s, 'features')]);
 if (d.design_choice) rows.push(['화면 디자인', labelOf(s, 'design_choice', d.design_choice) + (d.preview_change_request ? ` (변경 요청: ${d.preview_change_request})` : '')]);
 if (d.data_sources_requested) rows.push(['사용할 자료', sourcesLabel(s)]);
 if (d.data_scope_requested) rows.push(['이용 대상', scopeLabel(s)]);
 return rows;
}

// response-style.md 5.4: the completion rows plus the data details the user chose, so the plan can be checked in full.
export function summaryRows(s) {
 const d = s.decisions, rows = completionRows(s);
 const at = rows.findIndex(r => r[0] === '이용 대상');
 const extra = [];
 const basis = ['data_subject', 'sales_basis', 'metrics', 'breakdown', 'period', 'refresh'].filter(f => has(s, f)).map(f => labels(s, f));
 if (basis.length) extra.push(['자료 기준', basis.join(' · ')]);
 if (d.data_sources_requested?.includes('public_api'))
  extra.push(['외부 자료', ['public_subject', 'public_source', 'public_link'].filter(f => has(s, f)).map(f => labels(s, f)).join(' · ')]);
 if (d.data_sources_requested?.includes('file'))
  extra.push(['파일', [has(s, 'file_usage') && labels(s, 'file_usage'), has(s, 'file_uploader') && `올리는 사람: ${labels(s, 'file_uploader')}`, has(s, 'source_roles') && labels(s, 'source_roles')].filter(Boolean).join(' · ')]);
 if (d.data_operation === 'write_requested')
  extra.push(['입력·수정', [has(s, 'edit_target') && labels(s, 'edit_target'), has(s, 'edit_who') && `고치는 사람: ${labels(s, 'edit_who')}`].filter(Boolean).join(' · ')]);
 rows.splice(at < 0 ? rows.length : at, 0, ...extra.filter(r => r[1]));
 return rows;
}

// SKILL.md 5. Whether real company data can be connected, kept apart from whether the project can be created.
//  not_needed: no company data · approved: access (and write, if asked) approved
//  deferred_sample: not approved yet, platform policy allows building on sample data first · unconfirmed: neither known
export function dataConnection(s) {
 const d = s.decisions;
 if (!d.data_sources_requested?.includes('internal')) return 'not_needed';
 const ops = s.lookup?.operations || [];
 const writeOk = d.data_operation !== 'write_requested' || ops.some(o => o !== 'READ');
 if (s.facts.data_access === 'APPROVED' && writeOk) return 'approved';
 return s.facts.sample_data_policy === 'allowed' ? 'deferred_sample' : 'unconfirmed';
}

// At most two plain lines the user can understand or act on; everything else stays in the PLAN draft.
function userBlockers(s) {
 const d = s.decisions, out = [];
 if (d.data_scope_requested === 'undecided') out.push('자료 이용 대상을 아직 정하지 않았어요.');
 if (d.data_sources_requested?.includes('internal')) {
  if (s.facts.data_access !== 'APPROVED') out.push(s.msg.dataAccessNeeded);
  else if (dataConnection(s) !== 'approved') out.push(s.msg.dataWriteNeeded);
 }
 return out.slice(0, 2);
}

function previewLines(s) {
 const p = s.previewLine;
 if (!p) return [];
 s.previewLine = null;
 if (p.display !== 'link') return [s.msg.previewOpened[p.stage]];
 // Without the pane the link is only needed where the user decides by looking: features and design, not the final refresh.
 return p.stage === 'final' ? [] : [s.msg.previewFallback, `[${s.msg.previewLinkLabel}](${p.url})`];
}

// 을/를, 으로/로 after a Korean word (final consonant check); non-Hangul endings take the vowel form.
function josa(word, withFinal, withoutFinal) {
 const c = word.charCodeAt(word.length - 1) - 0xac00;
 if (c < 0 || c > 11171) return withoutFinal;
 const fin = c % 28;
 if (withFinal === '으로') return fin === 0 || fin === 8 ? withoutFinal : withFinal;   // ㄹ takes 로
 return fin ? withFinal : withoutFinal;
}

export function renderQuestion(s, step) {
 const options = fillOptions(s, step);
 const lines = [stageLine(s, step), ''];
 lines.push(`### ${step.title}`);
 lines.push(step.explain);
 lines.push(...previewLines(s));
 if (step.id === 'design' && s.facts.images_not_visible) lines.push(...options.map(o => `- ${o.label}: ${o.description}`));
 if (step.id === 'similar_app' && s.facts.similar_app_names?.length) lines.push(`찾은 앱: ${s.facts.similar_app_names.join(', ')}`);
 if (step.id === 'create_approval') {
  const name = s.decisions.project_display_name, vis = labelOf(s, 'visibility', s.decisions.visibility);
  const visLabel = (s.facts.allowed_visibility || []).find(v => v.value === s.decisions.visibility)?.label || vis;
  lines.push(`'${name}'${josa(name, '을', '를')} ${recommendProjectType(s).label}으로, 공개 범위는 '${visLabel}'${josa(visLabel, '으로', '로')} 만들어요.`);
  if (dataConnection(s) === 'deferred_sample') lines.push(s.msg.sampleDataDeferred);
 }
 if (step.id === 'fix_name') {
  if (s.pendingFix?.max) lines.push(`이름은 ${s.pendingFix.max}자 이하여야 해요.`);
  lines.push('원하는 이름은 직접 입력으로 적어 주세요.');
 }
 if (step.id === 'create_reapproval') lines.push('', ...scopeChanges(s).map(c => `- ${c.label}: ${c.before} → ${c.after}`));
 if (step.id === 'plan_confirm') {
  lines.push('', '| 항목 | 내용 |', '| --- | --- |', ...summaryRows(s).map(([k, v]) => `| ${k} | ${v} |`));
  const blockers = userBlockers(s);
  if (blockers.length) lines.push('', '**확인이 필요한 것**', ...blockers.map(b => `- ${b}`));
 }
 const isFirst = !s.transcript.some(t => t.kind === 'question');
 if (s.facts.mock && (isFirst || step.id === 'plan_confirm')) lines.push('', s.msg.mockNote);
 const quotes = s.notices.splice(0).map(n => `> ${n}`);
 const summary = soFar(s);
 if (summary && s.lastStage && s.lastStage !== step.stage && step.id !== 'plan_confirm') quotes.push(`> 지금까지: ${summary}`);
 if (quotes.length) lines.push('', ...quotes);
 lines.push('', step.id === 'plan_confirm' ? '---' : null, NEXT[step.id] ?? DATA_NEXT);
 const question = step.multiSelect ? `${step.title} (여러 개 선택 가능)` : step.title;
 return {
  text: lines.filter(l => l !== null).join('\n'),
  askUserQuestion: { questions: [{ question, header: step.header, multiSelect: !!step.multiSelect, options: options.map(o => ({ label: o.label, description: o.description })) }] },
  options,
 };
}

// response-style.md 5.5: the message after the plan is confirmed and the draft is saved.
// It never says data approval makes creation impossible; it says what is still being checked.
export function renderPlanSaved(s, keptExisting) {
 const gate = creationGate(s), d = s.decisions;
 const saved = keptExisting ? '기존 기획서는 그대로 두고 새 기획서를 따로 저장했어요.' : '기획서를 정리해 두었어요.';
 const lines = [`${HEADER} · ${stageOf(s, 'review').name} (5/${PLANNING_STAGES})`, '', '### 기획을 확정했어요', saved, '',
  '| 항목 | 내용 |', '| --- | --- |', ...completionRows(s).map(([k, v]) => `| ${k} | ${v} |`), ''];
 if (gate.can_ask_approval) {
  if (dataConnection(s) === 'deferred_sample') lines.push(s.msg.sampleDataDeferred);
  lines.push('이어서 프로젝트를 만들지 따로 여쭤볼게요.');
 } else if (d.data_scope_requested === 'undecided') {
  lines.push(s.msg.scopeUndecided, '정하시면 "이용 대상은 ○○로 할게요"라고 말씀해 주세요.');
 } else {
  const why = [...userBlockers(s), s.msg.creationCheckNeeded];
  lines.push(why.join(' '), '확인이 끝나면 "프로젝트 만들어 줘"라고 말씀해 주세요. 그때 만들기 전에 한 번 더 확인할게요.');
 }
 return lines.join('\n');
}

// reply: {labels:[...]} | {other:'text'} | {labels:[...], other:'text'} | '[No preference]'
export function answer(s, step, reply, options = fillOptions(s, step)) {
 if (reply === NO_PREFERENCE || reply == null || (!reply.labels?.length && !reply.other)) return { recorded: false };
 const picked = (reply.labels || []).map(l => {
  const o = options.find(x => x.label === l);
  if (!o) throw new Error(`unknown option "${l}" for ${step.id}`);
  return o.value;
 });
 if (!step.multiSelect && picked.length > 1) throw new Error(`${step.id} takes one answer`);
 const other = typeof reply.other === 'string' ? reply.other.trim() : '';
 if (step.id === 'design' && other) {
  if (other === '안 보여요') { s.facts.images_not_visible = true; return { recorded: false, describe_in_text: true }; }
  s.decisions.preview_change_request = other;   // update the same preview and ask the design question again
  s.shown.delete('layouts');
  return { recorded: false, change_request: true };
 }
 if (step.id === 'project_name' && other) {
  if (other.length > 100 || /[\r\n\t]/.test(other)) throw new Error('project name must be one line of up to 100 characters');
  s.decisions.project_display_name = other;
  return { recorded: true };
 }
 const implies = [];
 if (other && step.other && (step.multiSelect || !picked.length)) {
  const mapped = step.other.map?.find(m => other.includes(m.match));
  if (mapped) { picked.push(mapped.value); s.decisions[`${step.field}_note`] = other; }
  else {
   picked.push(step.other.value);
   s.decisions[step.other.noteField || `${step.field}_note`] = other;
   implies.push(step.other.implies);
  }
 } else if (other) s.decisions[`${step.field}_note`] = other;
 if (!picked.length) return { recorded: false, needs_choice: true };
 s.decisions[step.field] = step.multiSelect ? [...new Set(picked)] : picked[0];
 for (const v of picked) implies.push(options.find(o => o.value === v)?.implies);
 for (const i of implies) applyImplies(s, i);
 if (step.id === 'plan_confirm' && picked[0] === 'confirmed') delete s.decisions.revise_target;
 if (step.id === 'revise_target') {
  const reset = s.flow.resets[picked[0]];
  for (const f of reset) { delete s.decisions[f]; s.implied.delete(f); }
  applyKnown(s, reset);
  if (picked[0] === 'features' || picked[0] === 'design_choice') s.shown.delete('layouts');
  if (picked[0] === 'data_sources_requested') { s.lookup = null; delete s.facts.data_access; }
  delete s.decisions.plan_confirmed; delete s.decisions.revise_target;
 }
 return { recorded: true };
}

export function recommendProjectType(s) {
 const d = s.decisions, src = d.data_sources_requested || [];
 if (d.data_operation === 'write_requested' || ['runtime_upload', 'periodic_refresh'].includes(d.file_usage))
  return { project_type: 'fullstack', label: '서버 처리가 함께 있는 앱', reason: '자료를 입력·수정하거나 파일을 올리려면 서버 처리가 필요해요' };
 if (src.includes('internal') && !s.facts.approved_common_api)
  return { project_type: 'fullstack', label: '서버 처리가 함께 있는 앱', reason: '회사 자료를 권한에 맞게 나눠 보여 주려면 서버 확인이 필요해요' };
 return { project_type: 'frontend', label: '화면만 있는 앱', reason: '별도 서버 없이 화면만으로 충분해요' };
}

// SKILL.md section 7. Plan confirmation alone never allows creation. Inputs come from contracts/mcp-tools.md (create_project)
// and the platform policy; a pending data approval blocks creation only while the platform has not said sample data is fine.
export function creationGate(s) {
 const d = s.decisions, missing = [];
 if (d.plan_confirmed !== 'confirmed') missing.push('plan_confirmed');
 if (s.facts.similar_apps === 'found' && d.similar_app_decision !== 'new') missing.push('similar_app_decision');
 if (!d.features?.length) missing.push('features');
 if (!d.design_choice) missing.push('design_choice');
 if (!d.data_sources_requested?.length) missing.push('data_sources_requested');
 if (d.data_sources_requested?.some(x => x !== 'none')) {
  if (!d.data_operation) missing.push('data_operation');
  if (!d.data_scope_requested || d.data_scope_requested === 'undecided') missing.push('data_scope_requested');
  if (d.data_operation === 'write_requested' && !d.edit_who) missing.push('edit_who');
 }
 const platform = [];
 if (!s.facts.platform_ready) platform.push('platform_not_ready');
 if (!(s.facts.allowed_visibility?.length)) platform.push('visibility_unconfirmed');
 if (!s.facts.template_id) platform.push('template_id_unconfirmed');
 if (s.facts.policy_status !== 'APPROVED') platform.push('policy_unconfirmed');
 const data_connection = dataConnection(s);
 if (data_connection === 'unconfirmed') platform.push('data_connection_unconfirmed');
 const can_ask_approval = !missing.length && !platform.length;
 return {
  plan_confirmed: d.plan_confirmed === 'confirmed', missing, platform_blockers: platform, user_blockers: userBlockers(s), data_connection,
  can_ask_approval, allowed: can_ask_approval && d.creation_approved === 'approved' && !!d.visibility,
 };
}

const LOOKUP_TEXT = {
 found: '후보 있음', none: '0건 — 목록에서 찾지 못함(회사에 자료가 없다는 뜻은 아님)', forbidden: '목록 조회 권한 없음', unavailable: '조회 실패 — 확인 미완료',
};
const CONNECTION_TEXT = {
 not_needed: '회사 자료 없음', approved: '승인 확인됨 — 연결 가능',
 deferred_sample: '미승인 — 플랫폼 정책상 샘플 데이터로 개발하고 실제 연결은 승인 후 별도 진행',
 unconfirmed: '미승인 — 샘플 데이터 개발 허용 여부 미확인, 생성 가능 여부 미확정',
};

// withCreation adds the creation log to the local draft only; the plan sent to create_project never carries it.
export function buildPlanMarkdown(s, { withCreation = false } = {}) {
 const d = s.decisions, t = recommendProjectType(s), gate = creationGate(s);
 const val = v => (v === undefined ? '**미확정**' : Array.isArray(v) ? v.map(x => `\`${x}\``).join(', ') : `\`${v}\``);
 const askedFields = new Set(s.flow.steps.filter(x => s.asked.includes(x.id)).map(x => x.field));
 const origin = f => [f in s.known && '요청에서 확인', askedFields.has(f) && '사용자 답', s.implied.has(f) && '답에서 추론'].filter(Boolean).join(' + ');
 const out = [`# ${d.project_display_name || '(이름 미정)'} — PLAN 초안`, '',
  '> 대화형 기획 결과(Mock). 기획 확정은 `create_project` 승인이 아니고, 요청한 자료 범위는 실제 접근 권한이 아니다.', '',
  '## 사용자 선택', '| 항목 | 값 | 출처 |', '| --- | --- | --- |'];
 const fields = s.flow.steps.filter(x => x.type === 'question' && x.stage !== 'create').map(x => x.field);
 for (const f of [...fields.slice(0, fields.indexOf('design_choice') + 1), 'preview_change_request', ...fields.slice(fields.indexOf('design_choice') + 1)]) {
  if (['similar_check', 'revise_target'].includes(f)) continue;
  if (!(f in d) && !['features', 'design_choice', 'plan_confirmed'].includes(f)) continue;
  const note = d[`${f}_note`] ? ` (직접 입력: ${d[`${f}_note`]})` : '';
  out.push(`| \`${f}\` | ${val(d[f])}${note} | ${f in d ? origin(f) : '-'} |`);
 }
 out.push('', '## 확인 상태',
  `- 유사 앱 조회: ${s.facts.similar_apps === 'unavailable' ? '확인 미완료' : s.facts.similar_apps === 'none' ? '0건' : '결과 있음'}`,
  `- 자료 목록 조회: ${s.lookup ? `${LOOKUP_TEXT[s.lookup.status]}${s.lookup.names?.length ? ` (${s.lookup.names.join(', ')})` : ''}` : '해당 없음'}`,
  `- 자료 접근: 요청 범위 ${val(d.data_scope_requested)} / 실제 승인 ${s.facts.data_access ? `\`${s.facts.data_access}\`` : '**미확정**'}` +
   (s.lookup?.operations ? ` / 허용 작업 ${val(s.lookup.operations)}` : ''),
  `- 실제 자료 연결: ${CONNECTION_TEXT[gate.data_connection]}`,
  `- 앱 구성(AI 판단): \`${t.project_type}\` — ${t.reason}`,
  `- 정책: ${s.facts.policy ? `\`${s.facts.policy.policy_set_id}\` v\`${s.facts.policy.policy_set_version}\`` : '**미확정**'}`,
  `- 생성 조건: ${gate.can_ask_approval ? '충족' : `미충족 (${[...gate.missing, ...gate.platform_blockers].join(', ')})`}`);
 if (withCreation && s.creation) {
  out.push('', '## 프로젝트 생성 요청 기록', '> 입력값 검증 오류 형식은 PROVISIONAL(contracts/create-project-validation.md). 거절된 값과 원문 메시지는 기록하지 않는다.', '',
   '| 차례 | 결과 | 문제 필드 → 처리 |', '| --- | --- | --- |');
  s.creation.attempts.forEach((a, i) => out.push(`| ${i + 1} | \`${a.outcome}\` | ${a.fixes.map(f => `\`${f.field ?? f.raw_field}\`(${f.kind}) → ${f.action}${f.reason ? ` (${f.reason})` : ''}`).join('<br>') || '-'} |`));
  out.push('', `- 최종 상태: \`${s.creation.final}\`${s.creation.status_checks ? ` (상태 조회 ${s.creation.status_checks}회)` : ''}`);
 }
 return out.join('\n') + '\n';
}

// ---------- project creation (references/create-validation.md) ----------
function visibilityLabel(s, value) {
 return (s.facts.allowed_visibility || []).find(v => v.value === value)?.label;
}

// What the user approved: name, who can open the app, what kind of app, how data gets connected and every business decision.
// The idempotency key, template and the platform's spelling of the app type are technical and stay outside it.
const NOT_IN_SCOPE = new Set(['plan_confirmed', 'revise_target', 'similar_check', 'creation_approved', 'creation_reapproved', 'fix_name', 'fix_name_note', 'fix_visibility', 'visibility', 'project_display_name']);
export function approvalScope(s) {
 const d = s.decisions;
 const decisions = Object.fromEntries(Object.keys(d).filter(k => !NOT_IN_SCOPE.has(k)).sort().map(k => [k, d[k]]));
 return { name: d.project_display_name, visibility: d.visibility, app_kind: recommendProjectType(s).project_type, data_connection: dataConnection(s), decisions };
}
const scopeKey = scope => JSON.stringify(scope);
export function withinApproval(s) {
 return !!s.approval && scopeKey(approvalScope(s)) === s.approval.key;
}
function recordApproval(s) {
 const scope = approvalScope(s);
 s.approval = { scope, key: scopeKey(scope) };
}
// Plain-language list of what moved outside the approval, for the re-approval question.
export function scopeChanges(s) {
 const before = s.approval.scope, now = approvalScope(s), out = [];
 if (before.name !== now.name) out.push({ label: '앱 이름', before: `'${before.name}'`, after: `'${now.name}'` });
 if (before.visibility !== now.visibility) out.push({ label: '공개 범위', before: `'${visibilityLabel(s, before.visibility)}'`, after: `'${visibilityLabel(s, now.visibility)}'` });
 if (before.app_kind !== now.app_kind) out.push({ label: '앱 구성', before: '이전 구성', after: recommendProjectType(s).label });
 if (scopeKey(before.decisions) !== scopeKey(now.decisions) || before.data_connection !== now.data_connection) out.push({ label: '기획 내용', before: '승인하신 기획', after: '고친 기획' });
 return out;
}

// Same input -> same key (safe retry); changed input or a key rule from the platform -> a new key.
function idempotencyKey(body, format = 'default') {
 const h = createHash('sha256').update(JSON.stringify(body)).digest('hex');
 if (format !== 'uuid') return `gscode-${h.slice(0, 32)}`;
 return `${h.slice(0, 8)}-${h.slice(8, 12)}-4${h.slice(13, 16)}-${'89ab'[parseInt(h[16], 16) & 3]}${h.slice(17, 20)}-${h.slice(20, 32)}`;
}
export function createPayload(s) {
 const d = s.decisions, rules = s.platformRules || {};
 const body = { name: d.project_display_name, project_type: rules.project_type_value ?? recommendProjectType(s).project_type, visibility: d.visibility,
  plan: buildPlanMarkdown(s), template_id: s.facts.template_id };
 return { ...body, idempotency_key: idempotencyKey(body, rules.key_format) };
}

function renderCreateMessage(s, key, extra = []) {
 const m = s.msg.create[key];
 const lines = [CREATE_HEADER, '', `### ${m.title}`, m.body, ...extra];
 if (key === 'ready') lines.push('', '| 항목 | 내용 |', '| --- | --- |', `| 서비스 이름 | ${s.decisions.project_display_name} |`, '| 상태 | 준비 완료 |');
 lines.push('', m.next);
 return lines.join('\n');
}

// After the user approved: request creation, fix only the fields the platform rejected, re-approve if a fix leaves the
// approved scope, then follow CREATING with a bounded number of status checks. Never re-creates after CREATING/FAILED.
async function runCreation(s, mcp, io) {
 const log = s.creation = { attempts: [], status_checks: 0, final: null };
 const stop = (final, key, extra = []) => { log.final = final; io.say(`create_${key}`, renderCreateMessage(s, key, extra)); };
 for (;;) {
  if (!withinApproval(s)) {
   const v = await io.ask('create_reapproval');
   if (v !== 'approved') return stop('declined', 'declined');
   recordApproval(s);
  }
  const payload = createPayload(s);
  const r = await mcp.call('create_project', payload);
  const attempt = { idempotency_key: payload.idempotency_key, project_type: payload.project_type, outcome: r.error?.code ?? r.status, fixes: [] };
  log.attempts.push(attempt);
  if (!r.error) return followStatus(s, mcp, io, r);
  const round = planFixRound(r, { visibility_labels: Object.fromEntries((s.facts.allowed_visibility || []).map(v => [v.value, v.label])),
   type_mapping: s.facts.platform_type_mapping, project_type: recommendProjectType(s).project_type });
  attempt.fixes = round.fixes.map(({ field, raw_field, kind, action, reason }) => ({ field, raw_field, kind, action, ...(reason ? { reason } : {}) }));
  if (round.action === 'stop') {
   log.stop_reason = round.reason ?? (r.error.code === 'IDEMPOTENCY_CONFLICT' ? 'idempotency_conflict' : 'platform_error');
   return stop('stopped', 'stopped', [s.msg.create.stopReasons[log.stop_reason] ?? s.msg.create.stopReasons.default]);
  }
  if (log.attempts.length >= MAX_CREATE_ATTEMPTS) {   // checked before asking anything more of the user
   log.stop_reason = 'too_many_attempts';
   return stop('stopped', 'stopped', [s.msg.create.stopReasons.too_many_attempts]);
  }
  for (const f of round.fixes) if (f.action === 'technical') s.platformRules = { ...s.platformRules, ...f.fix };
  for (const f of round.fixes.filter(x => x.action === 'ask')) {
   s.pendingFix = f;
   const v = await io.ask(f.question);
   s.pendingFix = null;
   if (v === 'stop') return stop('declined', 'declined');
   if (f.question === 'fix_name') s.decisions.project_display_name = v === 'custom' ? s.decisions.fix_name_note : v;
   if (f.question === 'fix_visibility') s.decisions.visibility = v;
  }
  io.planChanged();
 }
}

async function followStatus(s, mcp, io, r) {
 const log = s.creation;
 let st = r;
 if (st.status === 'CREATING') io.say('create_creating', renderCreateMessage(s, 'creating'));
 while (st.status === 'CREATING' && log.status_checks < MAX_STATUS_CHECKS) {
  log.status_checks++;
  st = await mcp.call('get_project_creation_status', { project_id: r.project_id });
  // A lookup failure has no status; FAILED also carries error, but with a status.
  if (st.error && !st.status) { log.final = 'status_unknown'; return io.say('create_statusUnknown', renderCreateMessage(s, 'statusUnknown')); }
 }
 log.project_id = r.project_id;
 log.final = st.status;
 if (st.status === 'READY') { log.repo_url = st.repo_url; return io.say('create_ready', renderCreateMessage(s, 'ready')); }
 if (st.status === 'FAILED') { log.error_code = st.error?.code; return io.say('create_failed', renderCreateMessage(s, 'failed')); }
 return io.say('create_stillCreating', renderCreateMessage(s, 'stillCreating'));
}

// SKILL.md 8.2: never overwrite a plan file this run did not create. PLAN.md if free, else PLAN.draft.md, -2, -3 ...
export function planFilePath(dir, ownFile = null) {
 if (ownFile) return ownFile;
 const first = path.join(dir, 'PLAN.md');
 if (!fs.existsSync(first)) return first;
 for (let i = 1; ; i++) {
  const p = path.join(dir, i === 1 ? 'PLAN.draft.md' : `PLAN.draft-${i}.md`);
  if (!fs.existsSync(p)) return p;
 }
}

// ---------- Mock MCP client (mock/server.mjs over stdio) ----------
export class MockMcp {
 constructor(scenario = 'ready', dataScenario = 'pending', env = {}) {
  this.calls = []; this.id = 0; this.pending = new Map();
  this.proc = spawn(process.execPath, [path.join(ROOT, 'mock/server.mjs')], { env: { ...process.env, GSCODE_SCENARIO: scenario, GSCODE_DATA_SCENARIO: dataScenario, ...env }, stdio: ['pipe', 'pipe', 'inherit'] });
  readline.createInterface({ input: this.proc.stdout }).on('line', line => {
   let m; try { m = JSON.parse(line); } catch { return; }
   const p = this.pending.get(m.id); if (p) { this.pending.delete(m.id); p(m.result); }
  });
 }
 rpc(method, params = {}) {
  const id = ++this.id;
  return new Promise(resolve => { this.pending.set(id, resolve); this.proc.stdin.write(JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n'); });
 }
 async call(name, args = {}) {
  if (name === 'create_project' && !this.canCreate?.()) throw new Error('create_project outside an approved, unchanged plan');
  this.calls.push(name);
  const r = await this.rpc('tools/call', { name, arguments: args });
  return JSON.parse(r.content[0].text);
 }
 close() { this.proc.stdin.end(); this.proc.kill(); }
}

// ---------- HTML screen preview (skills/gscode-plan/scripts/preview.ps1) ----------
export function runPreview(args) {
 if (process.platform !== 'win32') return { unsupported: true };
 const r = spawnSync('powershell.exe', ['-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', PREVIEW_SCRIPT, ...args], { encoding: 'utf8', timeout: 120000 });
 const out = JSON.parse(r.stdout.trim().split(/\r?\n/).pop());
 if (out.error) throw new Error(out.error);
 return out;
}

// Create the one preview page on first use, update the same file afterwards, then show it the way the host allows.
function showPreview(s, stage, args, previews) {
 const r = runPreview(s.preview ? ['-Preview', s.preview.path, '-Stage', stage, ...args] : ['-Stage', stage, ...args]);
 if (r.unsupported) { previews.push({ stage, unsupported: true }); return; }
 const host = s.facts.host_preview;
 let display = 'link';
 if (host === 'auto') display = s.preview?.opened ? 'pane-refresh' : 'pane-open';
 if (!s.preview) s.preview = { path: r.path, url: r.url, opened: false };
 if (display !== 'link') s.preview.opened = true;
 previews.push({ stage, path: r.path, created: r.created, revision: r.revision, features: r.features, design: r.design, display });
 s.previewLine = { stage, display, url: r.url };
 s.transcript.push({ kind: 'preview', stage, display, revision: r.revision });
}

// ---------- scripted run ----------
export async function runScenario(sc) {
 const s = createSession({ name_suggestions: sc.name_suggestions, skip_feature_examples: !!sc.skip_feature_examples, host_preview: sc.host_preview || 'auto', ...(sc.platform || {}) }, sc.known || {});
 const answers = Object.fromEntries(Object.entries(sc.answers || {}).map(([k, v]) => [k, Array.isArray(v) ? [...v] : [v]]));
 const mcp = new MockMcp(sc.mcp_scenario || 'ready', sc.data_scenario || 'pending',
  { GSCODE_CREATE_SCENARIO: (sc.create_scenario || []).join(','), GSCODE_VALIDATION_SHAPE: sc.validation_shape || 'details' });
 const previews = [];
 let cleaned = null, planFile = null, keptExisting = false;
 const searchApps = async () => {
  const r = await mcp.call('search_similar_apps', { query: sc.request });
  s.facts.similar_apps = r.error ? 'unavailable' : r.matched_count ? 'found' : 'none';
  s.facts.similar_app_names = r.apps?.map(a => a.name) || [];
 };
 // SKILL.md 5.1: look up company data once company data is chosen. Failure, zero results and no permission stay distinct.
 const searchData = async () => {
  const d = s.decisions;
  const r = await mcp.call('search_data_sources', { query: [sc.request, d.data_subject && labels(s, 'data_subject')].filter(Boolean).join(' / '),
   project_context: { purpose: sc.request, features: d.features, sources: d.data_sources_requested } });
  const status = r.error ? (r.error.code === 'FORBIDDEN' ? 'forbidden' : 'unavailable') : r.sources?.length ? 'found' : 'none';
  const src = r.sources?.[0];
  s.lookup = { status, names: r.sources?.map(x => x.name) || [], access: src?.access_status ?? null, operations: src?.allowed_operations ?? null };
  s.facts.data_access = status === 'found' ? src.access_status : LOOKUP_ACCESS[status];
  const key = status === 'found' && src.access_status === 'APPROVED' ? 'approved' : status;
  s.notices.push(s.msg.dataLookup[key].replace('{names}', s.lookup.names.join(', ')));
 };
 try {
  await searchApps();
  if (s.facts.similar_apps === 'none') s.notices.push(s.msg.similarNone);
  for (let guard = 0; guard < 80; guard++) {
   if (s.decisions.data_sources_requested?.includes('internal') && !s.lookup) await searchData();
   const step = nextStep(s);
   if (!step) break;
   if (step.type === 'preview') {
    const feats = step.features === 'all' ? ALL_FEATURES : s.decisions.features;
    const args = ['-Features', feats.join(',')];
    if (step.previewStage === 'design') args.push('-Note', s.decisions.preview_change_request || '');
    showPreview(s, step.previewStage, args, previews);
    s.shown.add(step.id);
    continue;
   }
   if (step.id === 'plan_confirm' && !s.facts.policy) {
    const rules = await mcp.call('get_rules', { project_type: recommendProjectType(s).project_type });
    if (!rules.error) { s.facts.policy = { policy_set_id: rules.policy_set_id, policy_set_version: rules.policy_set_version }; s.facts.policy_status ??= rules.approval_status; }
   }
   const msg = renderQuestion(s, step);
   s.transcript.push({ kind: 'question', step: step.id, stage: step.stage, text: msg.text, askUserQuestion: msg.askUserQuestion });
   s.asked.push(step.id); s.lastStage = step.stage;
   const queue = answers[step.id];
   if (!queue?.length) throw new Error(`no scripted answer for ${step.id}`);
   const res = answer(s, step, queue.shift(), msg.options);
   s.transcript.push({ kind: 'answer', step: step.id, ...res });
   if (step.afterAnswer?.previewStage && step.field in s.decisions && s.preview)
    showPreview(s, step.afterAnswer.previewStage, ['-Design', s.decisions[step.field]], previews);
   if (step.id === 'similar_retry' && s.decisions.similar_check === 'retry') { delete s.decisions.similar_check; await searchApps(); }
   if (step.id === 'create_approval' && s.decisions.creation_approved === 'approved') recordApproval(s);
   if (step.id === 'data_scope' && ['self', 'own_department'].includes(s.decisions.data_scope_requested) && s.decisions.features?.includes('departments'))
    s.notices.push(s.msg.scopeLimitsComparison);
   if (step.id === 'plan_confirm' && s.decisions.plan_confirmed === 'confirmed') {
    if (sc.workdir) {
     planFile = planFilePath(sc.workdir, planFile);
     keptExisting = keptExisting || path.basename(planFile) !== 'PLAN.md';
     fs.writeFileSync(planFile, buildPlanMarkdown(s), 'utf8');
    }
    s.transcript.push({ kind: 'message', step: 'plan_saved', text: renderPlanSaved(s, keptExisting) });
   }
  }
  if (sc.execute_creation && creationGate(s).allowed) {
   mcp.canCreate = () => withinApproval(s) && creationGate(s).allowed;
   const fixes = Object.fromEntries((s.flow.createFixes || []).map(q => [q.id, q]));
   await runCreation(s, mcp, {
    ask: async id => {
     const q = fixes[id];
     delete s.decisions[q.field];
     for (let tries = 0; tries < 3 && !(q.field in s.decisions); tries++) {
      const msg = renderQuestion(s, q);
      s.transcript.push({ kind: 'question', step: id, stage: q.stage, text: msg.text, askUserQuestion: msg.askUserQuestion });
      s.asked.push(id); s.lastStage = q.stage;
      const queue = answers[id];
      if (!queue?.length) throw new Error(`no scripted answer for ${id}`);
      s.transcript.push({ kind: 'answer', step: id, ...answer(s, q, queue.shift(), msg.options) });
     }
     if (!(q.field in s.decisions)) throw new Error(`${id} got no usable answer`);
     return s.decisions[q.field];
    },
    say: (step, text) => s.transcript.push({ kind: 'message', step, text }),
    planChanged: () => { if (planFile) fs.writeFileSync(planFile, buildPlanMarkdown(s, { withCreation: true }), 'utf8'); },
   });
   if (planFile) fs.writeFileSync(planFile, buildPlanMarkdown(s, { withCreation: true }), 'utf8');
  }
 } finally {
  if (s.preview) cleaned = { path: s.preview.path, ...runPreview(['-Cleanup', s.preview.path]) };
  mcp.close();
 }
 const gate = creationGate(s);
 return {
  asked: s.asked, transcript: s.transcript, decisions: s.decisions, known: Object.keys(s.known), implied: [...s.implied],
  facts: { similar_apps: s.facts.similar_apps, data_access: s.facts.data_access ?? null, data_lookup: s.lookup?.status ?? null },
  tool_calls: mcp.calls, previews, cleaned, plan_file: planFile, gate, project_type: recommendProjectType(s).project_type,
  would_request_create_project: gate.allowed, plan_markdown: buildPlanMarkdown(s, { withCreation: true }),
  creation: s.creation ?? null, within_approval: withinApproval(s),
 };
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
 const sc = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
 runScenario(sc).then(r => process.stdout.write(JSON.stringify(r) + '\n'), e => { process.stderr.write(String(e.stack || e) + '\n'); process.exit(1); });
}
