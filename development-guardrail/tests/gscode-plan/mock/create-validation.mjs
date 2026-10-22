// Dependency-free handling of create_project input-validation failures (skills/gscode-plan/references/create-validation.md).
// PROVISIONAL: the platform validates create_project input with Spring Validation, but the error response format is NOT
// agreed yet (contracts/create-project-validation.md). normalizeValidationError() therefore only reads the candidate shapes
// listed below and returns { ok:false } for anything else, so nothing is guessed from an unknown format.
//
//   A. error.details[]  : { field, constraint, message?, allowed_values?, max?, pattern?, format? }   (Mock default)
//   B. errors[]         : { field, code, defaultMessage?, rejectedValue? }  — Spring BindingResult-like, camelCase fields
//
// rejectedValue / message text are never shown to the user or written to PLAN (they may echo the plan body).

// create_project input fields (contracts/mcp-tools.md 3.5) and the spellings an error may use for them.
const FIELD_ALIASES = {
 name: ['name'], project_type: ['project_type', 'projectType'], visibility: ['visibility'], plan: ['plan'],
 template_id: ['template_id', 'templateId'], idempotency_key: ['idempotency_key', 'idempotencyKey'],
};
const ALIAS_TO_FIELD = Object.fromEntries(Object.entries(FIELD_ALIASES).flatMap(([f, names]) => names.map(n => [n, f])));
export const UUID_PATTERN = '^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$';

function toField(raw) {
 if (typeof raw !== 'string' || !raw) return null;
 const last = raw.split('.').pop().replace(/\[\d+\]$/, '');   // "request.visibility" -> "visibility"
 return ALIAS_TO_FIELD[last] ?? null;
}

// -> { ok:true, errors:[{field, raw_field, constraint, allowed_values?, max?, pattern?, format?}] } | { ok:false, reason }
export function normalizeValidationError(response) {
 if (response?.error?.code !== 'VALIDATION_ERROR') return { ok: false, reason: 'not_validation_error' };
 const list = Array.isArray(response.error.details) ? response.error.details.map(d => ({ ...d, constraint: d.constraint }))
  : Array.isArray(response.errors) ? response.errors.map(e => ({ field: e.field, constraint: e.code }))
  : null;
 if (!list?.length) return { ok: false, reason: 'no_field_errors' };
 const errors = list.map(e => {
  const out = { field: toField(e.field), raw_field: String(e.field ?? ''), constraint: String(e.constraint ?? '') };
  for (const k of ['allowed_values', 'max', 'pattern', 'format']) if (e[k] !== undefined) out[k] = e[k];
  return out;
 });
 return { ok: true, errors };
}

// What kind of problem a field error is, from the constraint name and the hints the error carried.
export function kindOf(e) {
 const c = e.constraint.toLowerCase();
 if (['notblank', 'notnull', 'notempty'].includes(c)) return 'missing';
 if (['size', 'length', 'max'].includes(c)) return 'size';
 if (e.allowed_values || /allowed|oneof|enum/.test(c)) return 'not_allowed';
 if (c === 'pattern' || e.pattern || e.format) return 'format';
 return 'unknown';
}

// Who owns each field and whether it is part of what the user approved (references/create-validation.md table).
export const FIELD_POLICY = {
 name: { owner: 'user', in_approval: true },
 visibility: { owner: 'user', in_approval: true },
 plan: { owner: 'user', in_approval: true },
 project_type: { owner: 'ai', in_approval: 'meaning' },   // the kind of app is approved; its spelling is technical
 idempotency_key: { owner: 'ai', in_approval: false },
 template_id: { owner: 'platform', in_approval: false },
};

// One decision per field error:
//  technical: the AI fixes it by a platform rule, no question, no new approval
//  ask:       the user must make a business choice (AskUserQuestion), then the approval is checked again
//  stop:      nobody here may fix it — keep the plan, report in plain words, wait for the platform team
// ctx: { visibility_labels: {value: label}, type_mapping?: {frontend|fullstack: platformValue}, project_type }
export function decideFix(e, ctx = {}) {
 const kind = kindOf(e);
 const base = { field: e.field, raw_field: e.raw_field, kind };
 switch (e.field) {
  case 'idempotency_key':
   if (kind === 'missing') return { ...base, action: 'technical', fix: { key_format: 'default' } };
   if (kind === 'format' && (e.format === 'uuid' || e.pattern === UUID_PATTERN)) return { ...base, action: 'technical', fix: { key_format: 'uuid' } };
   return { ...base, action: 'stop', reason: 'key_rule_unknown' };
  case 'project_type': {
   const mapped = ctx.type_mapping?.[ctx.project_type];
   if (kind === 'not_allowed' && mapped && (!e.allowed_values || e.allowed_values.includes(mapped)))
    return { ...base, action: 'technical', fix: { project_type_value: mapped } };
   return { ...base, action: 'stop', reason: 'type_mapping_unconfirmed' };
  }
  case 'name':
   if (['missing', 'size'].includes(kind)) return { ...base, action: 'ask', question: 'fix_name', max: e.max };
   return { ...base, action: 'stop', reason: 'name_rule_unconfirmed' };   // e.g. a format rule: no transliterating a Korean name
  case 'visibility': {
   const allowed = e.allowed_values || [];
   if (['not_allowed', 'missing'].includes(kind) && allowed.length && allowed.every(v => ctx.visibility_labels?.[v]))
    return { ...base, action: 'ask', question: 'fix_visibility', allowed_values: allowed };
   return { ...base, action: 'stop', reason: 'visibility_values_unknown' };
  }
  case 'plan': return { ...base, action: 'stop', reason: 'plan_rule_unconfirmed' };   // approved content is never trimmed silently
  case 'template_id': return { ...base, action: 'stop', reason: 'platform_owned' };
  default: return { ...base, action: 'stop', reason: 'unknown_field' };
 }
}

// Plan the whole round at once: any stop wins (nothing is half-fixed), otherwise technical fixes plus questions.
export function planFixRound(response, ctx) {
 const parsed = normalizeValidationError(response);
 if (!parsed.ok) return { action: 'stop', reason: parsed.reason, fixes: [] };
 const fixes = parsed.errors.map(e => decideFix(e, ctx));
 return { action: fixes.some(f => f.action === 'stop') ? 'stop' : 'fix', reason: fixes.find(f => f.action === 'stop')?.reason ?? null, fixes };
}
