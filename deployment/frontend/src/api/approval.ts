// 배포 승인(APR-01 목록, APR-02 상세, APR-03~05 판정) API. 백엔드가 구현되어 있어 바로 호출합니다.
// 검사 결과와 AI 코드 검수 결과는 파이프라인 결과 연동(DEP-08) 뒤에 상세에 더합니다.

import { ApiError, get, getPage, post } from './http'
import type { PublishRequestMember, RequestedDataSource } from './publishRequest'

/** 공개 배포 요청의 상태. PENDING 말고는 끝난 상태입니다. */
export type ApprovalStatus = 'PENDING' | 'APPROVED' | 'CHANGE_REQUIRED' | 'REJECTED' | 'CANCELED'

/** 승인자의 판정. 보완 요청과 반려는 사유(의견)가 반드시 있어야 합니다. */
export type ReviewDecision = 'APPROVE' | 'REQUEST_CHANGES' | 'REJECT'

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
  /** 직전 승인에서 승인되지 않았던 요청 데이터 소스 수(화면의 「데이터 +n」) */
  newDataSourceCount: number
  status: ApprovalStatus
  requestedAt: string
  reviewer: Member | null
  reviewerComment: string | null
  closedAt: string | null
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
  /** 요청된 데이터 소스 전부. 승인할 때 일부를 제외할 수 있습니다. */
  dataSources: RequestedDataSource[]
  status: ApprovalStatus
  requestedAt: string
  reviewer: Member | null
  reviewerComment: string | null
  closedAt: string | null
  /** 승인되면 공개될 주소 */
  serviceUrl: string
  /** 심사 중인 개발 pod의 확인용 주소 */
  devServiceUrl: string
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

/** APR-01 처리가 끝난 요청(승인·보완 요청·반려). 최근에 처리한 요청부터 옵니다. */
export async function getDecidedApprovals(): Promise<ApprovalSummary[]> {
  const statuses = 'APPROVED,CHANGE_REQUIRED,REJECTED'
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

const DECISION_PATHS: Record<ReviewDecision, string> = {
  APPROVE: 'approve',
  REQUEST_CHANGES: 'request-changes',
  REJECT: 'reject',
}

/**
 * APR-03 승인 · APR-04 보완 요청 · APR-05 반려. reason은 승인자 의견으로 저장합니다(2000자 이하).
 * 승인할 때 excludedDataSourceIds로 요청된 데이터 소스 일부를 승인하지 않을 수 있고, 그때는 reason이 반드시 있어야 합니다.
 */
export function decide(
  publishRequestId: number,
  decision: ReviewDecision,
  reason?: string,
  excludedDataSourceIds: number[] = [],
): Promise<ReviewResult> {
  return post<ReviewResult>(`/approvals/${publishRequestId}/${DECISION_PATHS[decision]}`, {
    reason,
    ...(excludedDataSourceIds.length > 0 ? { excludedDataSourceIds } : {}),
  })
}
