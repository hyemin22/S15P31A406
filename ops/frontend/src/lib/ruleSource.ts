// 규칙 파일(development-guardrail/policies/README.md 형식)을 편집기 항목으로 나누고 다시 합칩니다.
// 형식 검증의 기준은 서버(OPS-16·17)입니다. 여기서는 편집기를 채울 만큼만 느슨하게 읽고, 못 읽으면 원문 편집으로 둡니다.

export type RuleSeverity = 'BLOCK' | 'WARN' | 'INFO'
/** 사용자 저장소의 gscode.yaml `type`과 같은 값입니다. */
export type RuleAppType = 'frontend' | 'fullstack'

export const RULE_SECTIONS = ['규칙', '이유', '지키는 예시', '어기는 예시', '고치는 방법'] as const
export type RuleSectionName = (typeof RULE_SECTIONS)[number]

export const RULE_FOLDERS = ['common', 'frontend', 'backend'] as const
export type RuleFolder = (typeof RULE_FOLDERS)[number]

export const RULE_SEVERITIES: RuleSeverity[] = ['BLOCK', 'WARN', 'INFO']
export const RULE_APP_TYPES: RuleAppType[] = ['frontend', 'fullstack']

export interface RuleFields {
  folder: RuleFolder
  id: string
  title: string
  version: number
  severity: RuleSeverity
  appTypes: RuleAppType[]
  summary: string
  autoFixAllowed: boolean
  /** 머리말 auto_check. Jenkins 자동 검사를 켤지이며, 검사 구현이 없는 규칙은 true여도 AI 안내만 합니다. */
  autoCheck: boolean
  sections: Record<RuleSectionName, string>
}

/** 새 규칙의 빈 항목입니다. */
export function emptyRuleFields(id: string): RuleFields {
  return {
    folder: 'common',
    id,
    title: '',
    version: 1,
    severity: 'WARN',
    appTypes: ['frontend', 'fullstack'],
    summary: '',
    autoFixAllowed: false,
    autoCheck: false,
    sections: { 규칙: '', 이유: '', '지키는 예시': '', '어기는 예시': '', '고치는 방법': '' },
  }
}

/** `common/G-01.md` → `G-01` */
export function ruleIdOfPath(path: string): string {
  return (path.split('/').pop() ?? '').replace(/\.md$/, '')
}

function isFolder(value: string | undefined): value is RuleFolder {
  return RULE_FOLDERS.some((folder) => folder === value)
}

function isSeverity(value: string | undefined): value is RuleSeverity {
  return RULE_SEVERITIES.some((severity) => severity === value)
}

function isAppType(value: string): value is RuleAppType {
  return RULE_APP_TYPES.some((type) => type === value)
}

function isSection(value: string): value is RuleSectionName {
  return RULE_SECTIONS.some((name) => name === value)
}

/** 규칙 파일을 편집기 항목으로 나눕니다. 머리말이나 절을 알아볼 수 없으면 null입니다. */
export function parseRuleSource(path: string, source: string): RuleFields | null {
  const folder = path.split('/')[0]
  const normalized = source.replace(/\r\n/g, '\n')
  if (!isFolder(folder) || !normalized.startsWith('---\n')) return null
  const end = normalized.indexOf('\n---\n', 4)
  if (end < 0) return null
  const header = new Map<string, string>()
  for (const line of normalized.slice(4, end).split('\n')) {
    if (!line.trim()) continue
    const colon = line.indexOf(':')
    if (colon < 0) return null
    header.set(line.slice(0, colon).trim(), line.slice(colon + 1).trim())
  }
  const severity = header.get('severity')
  const version = Number(header.get('version'))
  const appTypes = (header.get('app_types') ?? '')
    .replace(/^\[|\]$/g, '')
    .split(',')
    .map((type) => type.trim())
  if (!isSeverity(severity) || !Number.isInteger(version) || !appTypes.every(isAppType)) return null

  const sections = emptyRuleFields('').sections
  let current: RuleSectionName | null = null
  let fence = false
  const seen = new Set<RuleSectionName>()
  for (const line of normalized.slice(end + 5).split('\n')) {
    if (line.trimStart().startsWith('```')) fence = !fence
    if (!fence && line.startsWith('## ')) {
      const name = line.slice(3).trim()
      if (!isSection(name) || seen.has(name)) return null
      seen.add(name)
      current = name
    } else if (current) {
      sections[current] += `${line}\n`
    } else if (line.trim()) {
      return null
    }
  }
  for (const name of RULE_SECTIONS) sections[name] = sections[name].trim()

  return {
    folder,
    id: header.get('id') ?? '',
    title: header.get('title') ?? '',
    version,
    severity,
    appTypes: appTypes.filter(isAppType),
    summary: header.get('summary') ?? '',
    autoFixAllowed: header.get('auto_fix_allowed') === 'true',
    autoCheck: header.get(AUTO_CHECK) === 'true',
    sections,
  }
}

/** 머리말 값은 한 줄이어야 하므로 줄바꿈을 공백으로 바꿉니다. */
function oneLine(value: string): string {
  return value.replace(/\s*\n\s*/g, ' ').trim()
}

/** 편집기 항목을 규칙 파일 원문으로 합칩니다. 저장소의 Git 규칙 파일과 같은 모양입니다. */
export function composeRuleSource(fields: RuleFields): string {
  const header = [
    '---',
    `id: ${oneLine(fields.id)}`,
    `title: ${oneLine(fields.title)}`,
    `version: ${fields.version}`,
    `severity: ${fields.severity}`,
    `app_types: [${fields.appTypes.join(', ')}]`,
    `summary: ${oneLine(fields.summary)}`,
    `auto_fix_allowed: ${fields.autoFixAllowed}`,
    ...(fields.autoCheck ? [`${AUTO_CHECK}: true`] : []),
    '---',
  ].join('\n')
  const body = RULE_SECTIONS.map((name) => `## ${name}\n\n${fields.sections[name].trim()}\n`).join(
    '\n',
  )
  return `${header}\n\n${body}`
}

/** 규칙 파일의 경로입니다. */
export function rulePath(fields: Pick<RuleFields, 'folder' | 'id'>): string {
  return `${fields.folder}/${oneLine(fields.id)}.md`
}

/** 자동 검사 여부를 적는 머리말 키입니다. 없으면 false입니다. */
export const AUTO_CHECK = 'auto_check'
const AUTO_CHECK_LINE = /^auto_check[ \t]*:.*$/

/** 머리말 범위(--- 다음부터 닫는 --- 앞까지)입니다. 머리말이 없으면 null입니다. */
function headerRange(normalized: string): number | null {
  if (!normalized.startsWith('---\n')) return null
  const end = normalized.indexOf('\n---\n', 4)
  return end < 0 ? null : end
}

/** 규칙 파일 머리말의 auto_check가 true인지 봅니다. */
export function ruleAutoCheck(source: string): boolean {
  const normalized = source.replace(/\r\n/g, '\n')
  const end = headerRange(normalized)
  if (end === null) return false
  return normalized
    .slice(4, end)
    .split('\n')
    .some(
      (line) => AUTO_CHECK_LINE.test(line) && line.slice(line.indexOf(':') + 1).trim() === 'true',
    )
}

/**
 * 머리말의 auto_check를 맞춘 원문입니다(서버 RuleFileParser.withAutoCheck와 같은 규칙).
 * 켤 때 키가 없으면 auto_fix_allowed 다음 줄에 넣고, 끌 때 키가 없으면 그대로 둡니다.
 */
export function withAutoCheck(source: string, enabled: boolean): string {
  const normalized = source.replace(/\r\n/g, '\n')
  const end = headerRange(normalized)
  if (end === null) return normalized
  const lines = normalized.slice(4, end).split('\n')
  const index = lines.findIndex((line) => AUTO_CHECK_LINE.test(line))
  if (index >= 0) lines[index] = `${AUTO_CHECK}: ${enabled}`
  else if (!enabled) return normalized
  else {
    const after = lines.findIndex((line) => line.split(':')[0]?.trim() === 'auto_fix_allowed')
    lines.splice(after >= 0 ? after + 1 : lines.length, 0, `${AUTO_CHECK}: true`)
  }
  return `---\n${lines.join('\n')}${normalized.slice(end)}`
}

/** auto_check 줄을 뺀 원문입니다. 자동 검사만 바꾼 규칙을 내용이 바뀐 규칙으로 보지 않을 때 씁니다. */
export function withoutAutoCheck(source: string): string {
  const normalized = source.replace(/\r\n/g, '\n')
  const end = headerRange(normalized)
  if (end === null) return normalized
  const lines = normalized
    .slice(4, end)
    .split('\n')
    .filter((line) => !AUTO_CHECK_LINE.test(line))
  return `---\n${lines.join('\n')}${normalized.slice(end)}`
}
