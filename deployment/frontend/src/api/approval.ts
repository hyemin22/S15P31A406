// 배포 승인(APR-01 목록, APR-02 상세, APR-03·04 판정, APR-06 보안 검사 다시 하기) API. 백엔드가 구현되어 있어 바로 호출합니다.
// 상세에는 공개 요청 때 다시 돌린 Trivy 결과와 거버넌스 RAG 결과가 있습니다(ADR 0047). AI 코드 검수 결과는 아직 없습니다.

import type { AccessScope } from './accessScope'
import { ApiError, get, getPage, post } from './http'
import type {
  PublishRequestMember,
  RagResult,
  RagStatus,
  RequestedDataSource,
} from './publishRequest'

/**
 * 공개 배포 요청의 상태. PENDING·PROMOTING 말고는 끝난 상태입니다. 반려(REJECTED)는 없앤 판정이라 지난 기록에만 있습니다.
 * 승인하면 PROMOTING(승인됨 · 공개 전환 중)을 거칩니다. 앱 전용 DB를 쓰는 앱은 APPROVED나
 * PROMOTION_FAILED(승인되었으나 마이그레이션 · 기동 실패로 거부됨)로 끝나고(ADR 0035),
 * 그 밖의 앱은 데이터 권한을 받은 새 버전이 뜬 뒤 APPROVED로 끝나고, 새 버전이 뜨지 못하면 PROMOTION_FAILED(새 버전 기동 실패),
 * 배포 플랫폼 장애로 반영하지 못하면 PENDING으로 되돌아갑니다.
 */
export type ApprovalStatus =
  | 'PENDING'
  | 'APPROVED'
  | 'CHANGE_REQUIRED'
  | 'REJECTED'
  | 'CANCELED'
  | 'PROMOTING'
  | 'PROMOTION_FAILED'

/**
 * 공개 승인 전환의 단계. 전환 중이면 지금 단계, 실패했으면 실패한 단계입니다.
 * 앱 DB 전환이 없는 승인은 반영하는 동안(새 버전 기동 대기 포함)과 새 버전 기동 실패에 SWITCH_ROUTE입니다.
 */
export type PromotionStep =
  | 'RESERVE_SPACE'
  | 'LOCK_WRITES'
  | 'CLONE'
  | 'MIGRATE'
  | 'RESTART'
  | 'SWITCH_ROUTE'
  | 'UNLOCK_WRITES'

const APP_DATABASE_STEPS: readonly PromotionStep[] = [
  'RESERVE_SPACE',
  'LOCK_WRITES',
  'CLONE',
  'MIGRATE',
  'RESTART',
]

/** 앱 DB 공개 전환에서 공개 주소를 바꾸기 전 단계인지. 이 단계들은 공개 DB를 준비 · 복제 · 마이그레이션하고 새 버전을 띄웁니다. */
export function isAppDatabaseStep(step: PromotionStep | null | undefined): boolean {
  return step != null && APP_DATABASE_STEPS.includes(step)
}

/** 전환이 실패한 까닭을 쉬운 말로. 마이그레이션 실패와 새 버전 기동 실패를 나누고, 나머지는 공개 DB 준비 실패입니다. */
export function promotionFailureLabel(step: PromotionStep | null | undefined): string {
  const reason =
    step === 'MIGRATE'
      ? '마이그레이션 실패'
      : step === 'RESTART' || step === 'SWITCH_ROUTE'
        ? '새 버전 기동 실패'
        : '공개 DB 준비 실패'
  return `승인되었으나 ${reason}로 거부됨`
}

/**
 * 공개 요청 때 다시 돌린 Trivy 취약점 검사의 상태. FAIL은 실패 기준(고칠 버전이 있는 CRITICAL·HIGH)이 하나라도 있는 것,
 * WARN은 경고만 있는 것, ERROR는 검사하지 못한 것입니다. 검사 중이면 결과가 없습니다(null).
 */
export type TrivyStatus = 'PASS' | 'WARN' | 'FAIL' | 'ERROR'

/** Trivy가 찾은 취약점 하나. blocking은 실패 기준(고칠 버전이 있는 CRITICAL·HIGH)에 해당하는지입니다. */
export interface TrivyFinding {
  id: string
  severity: string
  target: string | null
  package: string | null
  installedVersion: string | null
  fixedVersion: string | null
  title: string | null
  /** 취약점 설명(500자까지). 화면에는 쓰지 않고, 설명을 남기기 전(S15P31A406-521)의 결과에는 없습니다. */
  description?: string | null
  blocking: boolean
}

/** 공개 요청 때 다시 돌린 Trivy 결과(APR-02). findings는 심각도 순 최대 200건이고, summary는 자르기 전 전체 건수입니다. */
export interface TrivyResult {
  status: TrivyStatus
  scanId: string | null
  scannedAt: string | null
  trivyVersion: string | null
  /** 검사에 쓴 취약점 DB를 갱신한 일시 */
  dbUpdatedAt: string | null
  summary: Record<string, number>
  findings: TrivyFinding[]
  buildUrl: string | null
  /** ERROR의 이유 */
  error: string | null
}

/**
 * 지금 승인할 수 없는 까닭(APR-02). TRIVY_RUNNING: 취약점 검사 중, TRIVY_ERROR: 검사하지 못함,
 * RAG_MISSING: 기획서 보안 검사 결과 없음, TRIVY_FAIL: 취약점 검사가 실패 기준에 해당.
 * 승인할 수 있거나 심사가 끝났으면 null입니다.
 */
export type ApprovalBlock = 'TRIVY_RUNNING' | 'TRIVY_ERROR' | 'RAG_MISSING' | 'TRIVY_FAIL'

/** 승인 버튼을 막은 이유. 화면이 버튼 옆과 툴팁에 그대로 보여 줍니다. */
export const APPROVAL_BLOCK_REASONS: Record<ApprovalBlock, string> = {
  TRIVY_RUNNING: '보안 검사(Trivy)가 끝나야 승인할 수 있습니다.',
  TRIVY_ERROR: '보안 검사(Trivy)를 하지 못해 승인할 수 없습니다. 다시 검사해 결과를 받아 주세요.',
  RAG_MISSING: '거버넌스 보안 검사 결과가 없어 승인할 수 없습니다. 다시 검사해 결과를 받아 주세요.',
  TRIVY_FAIL:
    '보안 검사(Trivy)에서 실패 기준에 해당하는 취약점이 나와 승인할 수 없습니다. 보완 요청으로 버전을 올리게 해 주세요.',
}

/** 승인자의 판정. 승인과 보완 요청 두 가지이고, 보완 요청은 사유(의견)가 반드시 있어야 합니다. */
export type ReviewDecision = 'APPROVE' | 'REQUEST_CHANGES'

export type Member = PublishRequestMember

/** 승인 목록(APR-01)의 한 줄. publishRequestId는 공개 배포 요청 ID이고, 개발 배포 ID(Jenkins 실행 ID)와 다릅니다. */
export interface ApprovalSummary {
  publishRequestId: number
  projectId: number
  projectName: string
  /** 심사할 이미지. 버전은 imageVersion()으로 꺼냅니다. */
  imageName: string
  requester: Member
  /** 같은 앱에 앞서 승인된 요청이 없는 첫 공개면 true */
  firstRelease: boolean
  /** 직전 승인(지금 공개된 버전)과 같은 버전의 요청이면 true. 코드는 그대로이고 공개 범위·사용 데이터만 바꿉니다(S15P31A406-423). */
  sameVersion?: boolean
  /** 직전 승인에서 승인되지 않았던 요청 데이터 소스 수(화면의 「데이터 +n」) */
  newDataSourceCount: number
  status: ApprovalStatus
  requestedAt: string
  reviewer: Member | null
  reviewerComment: string | null
  closedAt: string | null
  /** Trivy 검사 상태. 검사 중이면 null */
  trivyStatus?: TrivyStatus | null
  /** 거버넌스 보안 검사 상태. 꺼져 있었거나 이 기능 전의 요청은 null */
  ragStatus?: RagStatus | null
}

/** 승인 요청 상세(APR-02) */
export interface ApprovalDetail {
  publishRequestId: number
  projectId: number
  projectName: string
  imageName: string
  changeLog: string
  requester: Member
  firstRelease: boolean
  /** 직전 승인(지금 공개된 버전)과 같은 버전의 요청이면 true. 코드는 그대로이고 공개 범위·사용 데이터만 바꿉니다(S15P31A406-423). */
  sameVersion?: boolean
  /** 요청된 데이터 소스 전부. 승인하면 전부를 허용하고, 하나라도 허용할 수 없으면 보완 요청합니다. */
  dataSources: RequestedDataSource[]
  /** 운영 주소를 열 수 있는 대상. 공개 범위를 받기 전의 지난 요청은 사내 전체입니다. */
  accessScope?: AccessScope | null
  status: ApprovalStatus
  requestedAt: string
  reviewer: Member | null
  reviewerComment: string | null
  closedAt: string | null
  /** 승인되면 공개될 주소 */
  serviceUrl: string
  /** 심사 중인 개발 pod의 확인용 주소 */
  devServiceUrl: string
  /** 앱 DB 공개 승인 전환의 단계. 앱 DB가 없는 앱은 null */
  promotionStep?: PromotionStep | null
  /** 전환 실패 사유(마이그레이션 로그 끝부분, 비밀값 가림) */
  promotionError?: string | null
  /** 공개 요청 때 다시 돌린 Trivy 결과. 검사 중이면 null */
  trivyResult?: TrivyResult | null
  /** 거버넌스 보안 검사(기획서) 결과. 꺼져 있었거나 이 기능 전의 요청은 null */
  ragResult?: RagResult | null
  /** 지금 승인할 수 없는 까닭. 승인할 수 있거나 심사가 끝났으면 null */
  approvalBlock?: ApprovalBlock | null
}

/** APR-06 응답. 결과는 1~2분 뒤 상세(APR-02)로 봅니다. */
export interface SecurityScanStarted {
  publishRequestId: number
  /** 검사 중이면 null, Jenkins를 부르지 못했으면 ERROR */
  trivyResult: TrivyResult | null
  ragResult: RagResult | null
}

/** 판정 결과(APR-03~05 응답) */
export interface ReviewResult {
  publishRequestId: number
  projectId: number
  status: ApprovalStatus
  reviewer: Member
  reviewerComment: string | null
  closedAt: string
}

// 한 화면에 모두 보여 주는 개수. 넘으면 페이지를 나누는 화면을 더합니다.
const LIST_SIZE = 100

/** APR-01 승인 대기 중인 모든 요청. 오래 기다린 요청부터 옵니다. */
export async function getPendingApprovals(): Promise<ApprovalSummary[]> {
  return (await getPage<ApprovalSummary>(`/approvals?status=PENDING&size=${LIST_SIZE}`)).data
}

/**
 * APR-01 처리한 요청(승인·보완 요청, 지난 기록의 반려, 앱 DB 공개 전환 중 · 전환 실패). 최근에 처리한 요청부터 옵니다.
 */
export async function getDecidedApprovals(): Promise<ApprovalSummary[]> {
  const statuses = 'APPROVED,CHANGE_REQUIRED,REJECTED,PROMOTING,PROMOTION_FAILED'
  return (await getPage<ApprovalSummary>(`/approvals?status=${statuses}&size=${LIST_SIZE}`)).data
}

/** APR-02 승인 요청 상세. 없으면 null */
export async function getApproval(publishRequestId: number): Promise<ApprovalDetail | null> {
  try {
    return await get<ApprovalDetail>(`/approvals/${publishRequestId}`)
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) {
      return null
    }
    throw error
  }
}

/**
 * APR-06 보안 검사 다시 하기. Trivy 결과가 없거나(검사 중) ERROR면 다시 검사하고,
 * 거버넌스 보안 검사 결과가 없으면 기획서도 다시 판정합니다(최대 1분).
 */
export function rescanSecurity(publishRequestId: number): Promise<SecurityScanStarted> {
  return post<SecurityScanStarted>(`/approvals/${publishRequestId}/security-scan`)
}

const DECISION_PATHS: Record<ReviewDecision, string> = {
  APPROVE: 'approve',
  REQUEST_CHANGES: 'request-changes',
}

/**
 * APR-03 승인 · APR-04 보완 요청. reason은 승인자 의견으로 저장합니다(2000자 이하).
 * 승인은 202와 상태 PROMOTING이고, 반영을 마치면 APPROVED가 됩니다. 앱 전용 DB 전환에 실패하면 PROMOTION_FAILED,
 * 그 밖의 반영에 실패하면 PENDING으로 되돌아갑니다.
 */
export function decide(
  publishRequestId: number,
  decision: ReviewDecision,
  reason?: string,
): Promise<ReviewResult> {
  return post<ReviewResult>(`/approvals/${publishRequestId}/${DECISION_PATHS[decision]}`, {
    reason,
  })
}
