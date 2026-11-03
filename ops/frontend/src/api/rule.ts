// 개발 규칙 조회(OPS-14) API. 운영 관리 API 명세서의 "개발 규칙 조회"가 기준입니다.
// master CI가 S3에 올린 지금 규칙(배포 플랫폼 get_rules·get_rule이 돌려주는 규칙)을 배포 확인용으로 봅니다(ADR 0040).
import { request } from '@/api/client'

export type RuleSeverity = 'BLOCK' | 'WARN' | 'INFO'
/** 사용자 저장소의 gscode.yaml `type`과 같은 값입니다. */
export type RuleAppType = 'frontend' | 'fullstack'

/** 지금 규칙 하나 */
export interface RuleFileItem {
  path: string
  ruleId: string
  ruleVersion: number
  title: string
  severity: RuleSeverity
  appTypes: RuleAppType[]
  /** 규칙 파일 원문(Markdown) */
  source: string
}

export interface RuleOverview {
  /** 아직 올리지 않았으면 false이고 나머지는 비어 있습니다. */
  uploaded: boolean
  /** 올린 플랫폼 저장소 커밋. 로컬에서 커밋 없이 올렸으면 null입니다. */
  commitSha: string | null
  uploadedAt: string | null
  rules: RuleFileItem[]
}

/** OPS-14 지금 규칙의 목록과 원문, 올린 커밋과 시각(관리자) */
export async function getRuleOverview(): Promise<RuleOverview> {
  return (await request<{ data: RuleOverview }>('/api/v1/admin/rules')).data
}
