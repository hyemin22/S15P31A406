// 개발 규칙 관리(OPS-14~19) API. 운영 관리 API 명세서의 "개발 규칙 관리"가 기준입니다.
// 배포 플랫폼의 get_rules·get_rule(RULE-01·02)이 돌려주는 규칙 묶음을 관리자가 고쳐 발행합니다.
import { request, requestNoContent } from '@/api/client'
import type { RuleAppType, RuleSeverity } from '@/lib/ruleSource'

export type { RuleAppType, RuleSeverity }

export interface RulePublisher {
  memberId: number
  name: string | null
}

/** 올린 규칙 묶음 하나. Git에서 올린 첫 묶음은 basedOn·publishedBy가 없습니다. */
export interface RuleVersionItem {
  policySetVersion: string
  /** Jenkins가 이 묶음을 판정할 검사 버전 */
  checkRef: string
  /** Jenkins가 자동 검사하는 규칙. 나머지는 AI 안내만 합니다. */
  autoCheckedRuleIds: string[]
  basedOn: string | null
  publishedAt: string | null
  publishedBy: RulePublisher | null
  ruleCount: number
  current: boolean
}

export interface RuleOverview {
  /** 첫 묶음을 발행하기 전(빈 규칙 저장소)은 null입니다. */
  currentVersion: string | null
  /** 발행하면 붙을 검사 버전(Jenkins가 지원하는 마지막 검사 버전) */
  latestCheckRef: string
  /** latestCheckRef에 검사 구현이 있어 자동 검사를 켤 수 있는 규칙 */
  checkableRuleIds: string[]
  versions: RuleVersionItem[]
}

/** 묶음 안의 규칙 하나. autoChecked가 false면 자동 검사 없이 AI 안내만 합니다. */
export interface RuleFileItem {
  path: string
  ruleId: string
  ruleVersion: number
  title: string
  severity: RuleSeverity
  appTypes: RuleAppType[]
  autoChecked: boolean
  /** 규칙 파일 원문(Markdown) */
  source: string
}

export interface RuleBundle {
  policySetVersion: string
  checkRef: string
  basedOn: string | null
  publishedAt: string | null
  publishedBy: RulePublisher | null
  current: boolean
  rules: RuleFileItem[]
}

/** 초안의 규칙 파일. path는 `<common|frontend|backend>/G-xx.md`입니다. */
export interface RuleDraftFile {
  path: string
  source: string
}

/** 자동 검사는 규칙 파일 머리말의 `auto_check: true`로 켭니다. 검사 버전은 서버가 정합니다. */
export interface RuleDraft {
  /** 바탕 묶음. 현재 버전이 없을 때 첫 묶음을 만드는 초안만 null입니다. */
  baseVersion: string | null
  files: RuleDraftFile[]
}

/** get_rules가 AI에게 주는 목록 항목 */
export interface RuleSummary {
  ruleId: string
  ruleVersion: number
  title: string
  severity: RuleSeverity
  appTypes: RuleAppType[]
  summary: string
}

export interface RulesResponse {
  policySetId: string
  policySetVersion: string
  rules: RuleSummary[]
}

/** get_rule이 AI에게 주는 상세 */
export interface RuleDetail extends RuleSummary {
  policySetId: string
  policySetVersion: string
  text: string
  examples: { valid: string; invalid: string }
  remediation: { message: string; autoFixAllowed: boolean }
}

export type RuleChangeType = 'ADDED' | 'MODIFIED' | 'DELETED'

export interface RulePreview {
  /** 지금 발행하면 붙을 버전 */
  policySetVersion: string
  checkRef: string
  getRules: Record<RuleAppType, RulesResponse>
  rules: RuleDetail[]
  autoCheckedRuleIds: string[]
  changes: { ruleId: string; type: RuleChangeType }[]
  /** 바탕 묶음과 자동 검사 여부가 달라진 규칙(지운 규칙은 빼고) */
  autoCheckChanges: { ruleId: string; autoChecked: boolean }[]
  warnings: string[]
}

export interface RuleCurrent {
  policySetVersion: string
  checkRef: string
}

const BASE = '/api/v1/admin/rules'

/** OPS-14 현재 버전과 올린 묶음 목록(관리자) */
export async function getRuleOverview(): Promise<RuleOverview> {
  return (await request<{ data: RuleOverview }>(BASE)).data
}

/** OPS-15 묶음 하나의 규칙과 원문(관리자) */
export async function getRuleBundle(version: string): Promise<RuleBundle> {
  const path = `${BASE}/versions/${encodeURIComponent(version)}`
  return (await request<{ data: RuleBundle }>(path)).data
}

function postDraft<T>(path: string, draft: RuleDraft) {
  return request<{ data: T }>(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(draft),
  })
}

/** OPS-16 초안 미리보기(관리자). 발행과 같은 검증을 하고 저장하지 않습니다. */
export async function previewRuleDraft(draft: RuleDraft): Promise<RulePreview> {
  return (await postDraft<RulePreview>(`${BASE}/preview`, draft)).data
}

/** OPS-17 초안을 새 버전으로 발행하고 현재 버전으로 바꿉니다(관리자). */
export async function publishRuleDraft(draft: RuleDraft): Promise<RuleCurrent> {
  return (await postDraft<RuleCurrent>(`${BASE}/versions`, draft)).data
}

/** OPS-18 이미 올린 묶음을 현재 버전으로 바꿉니다(되돌리기, 관리자). */
export async function activateRuleVersion(policySetVersion: string): Promise<RuleCurrent> {
  const body = await request<{ data: RuleCurrent }>(`${BASE}/current`, {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ policySetVersion }),
  })
  return body.data
}

/** OPS-19 현재 버전이 아닌 묶음을 지웁니다(관리자). 현재 버전은 409 ERR-RULE-05입니다. */
export async function deleteRuleVersion(policySetVersion: string): Promise<void> {
  await requestNoContent(`${BASE}/versions/${encodeURIComponent(policySetVersion)}`, {
    method: 'DELETE',
  })
}
