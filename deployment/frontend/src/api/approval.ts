// 배포 승인(APR-*) API.
// 판정(APR-03~05)은 백엔드를 호출합니다. 목록(APR-01)과 상세(APR-02)는 백엔드 API가 아직 없어서
// 디자인 프로토타입과 같은 표본 데이터를 돌려줍니다. API를 구현하면 함수 본문만 HTTP 호출로 바꿉니다.

import { post } from './http'

/** 공개 배포 요청의 상태. PENDING 말고는 끝난 상태입니다. */
export type ApprovalStatus = 'PENDING' | 'APPROVED' | 'CHANGE_REQUIRED' | 'REJECTED' | 'CANCELED'

/** 승인자의 판정. 보완 요청과 반려는 사유(의견)가 반드시 있어야 합니다. */
export type ReviewDecision = 'APPROVE' | 'REQUEST_CHANGES' | 'REJECT'

export interface Member {
  memberId: number
  name: string
}

/** 승인 목록의 한 줄. publishRequestId는 공개 배포 요청 ID이고, 개발 배포 ID(Jenkins 실행 ID)와 다릅니다. */
export interface ApprovalSummary {
  publishRequestId: number
  projectId: number
  appName: string
  version: string
  requester: Member
  /** 처음 공개하는 앱이면 true */
  firstRelease: boolean
  /** 직전 승인 버전에 없던 데이터 소스 수 */
  newDataSourceCount: number
  /** 자동 점검에서 배포를 막지 않는 참고 항목 수. 막는 항목이 있으면 개발 배포부터 실패합니다. */
  checkWarningCount: number
  status: ApprovalStatus
  requestedAt: string
  reviewer: Member | null
  reviewerComment: string | null
  closedAt: string | null
}

export interface DataSourceUsage {
  name: string
  /** 직전 승인 버전에 없던 데이터 소스 */
  isNew: boolean
}

export interface CheckResult {
  summary: string
  result: 'PASSED' | 'WARNING'
}

export interface ApprovalDetail extends ApprovalSummary {
  changeLog: string
  dataSources: DataSourceUsage[]
  checks: CheckResult[]
  /** AI 코드 검수 의견(참고용, 배포에 영향 없음). 검수하지 않았으면 null */
  aiReviewComments: string[] | null
  /** 심사 중인 개발 pod의 확인용 주소 */
  devUrl: string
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

const HONG: Member = { memberId: 11, name: '홍길동' }
const LEE: Member = { memberId: 12, name: '이영희' }
const CHOI: Member = { memberId: 13, name: '최지연' }
const PARK: Member = { memberId: 14, name: '박민수' }

const REVIEWER: Member = { memberId: 2, name: '김승인' }

const DETAILS: ApprovalDetail[] = [
  {
    publishRequestId: 101,
    projectId: 1,
    appName: '판매량 대시보드',
    version: 'v1.3.8',
    requester: HONG,
    firstRelease: false,
    newDataSourceCount: 1,
    checkWarningCount: 0,
    status: 'PENDING',
    requestedAt: '2026-10-13T11:02:00+09:00',
    reviewer: null,
    reviewerComment: null,
    closedAt: null,
    changeLog: '지역·기간 필터, 전년 대비 증감률',
    dataSources: [
      { name: 'sales_daily', isNew: false },
      { name: 'region_master', isNew: true },
    ],
    checks: [
      { summary: '코드 품질 · 보안 검사 통과 (Medium 1)', result: 'PASSED' },
      { summary: '체크리스트 통과', result: 'PASSED' },
      { summary: '테스트 50 / 50', result: 'PASSED' },
    ],
    aiReviewComments: ['지역 코드 조회를 매 요청마다 반복합니다. 캐시를 권장합니다.'],
    devUrl: 'https://sales-dashboard-dev.gscode.co.kr',
  },
  {
    publishRequestId: 102,
    projectId: 2,
    appName: '차량 비용 관리',
    version: 'v2.0.1',
    requester: LEE,
    firstRelease: false,
    newDataSourceCount: 2,
    checkWarningCount: 4,
    status: 'PENDING',
    requestedAt: '2026-10-09T15:40:00+09:00',
    reviewer: null,
    reviewerComment: null,
    closedAt: null,
    changeLog: '차량별 유류비 집계, 월별 비용 추이 차트',
    dataSources: [
      { name: 'vehicle_master', isNew: false },
      { name: 'fuel_usage', isNew: true },
      { name: 'repair_history', isNew: true },
    ],
    checks: [
      { summary: '코드 품질 · 보안 검사 통과 (Medium 4)', result: 'WARNING' },
      { summary: '체크리스트 통과', result: 'PASSED' },
      { summary: '테스트 32 / 32', result: 'PASSED' },
    ],
    aiReviewComments: null,
    devUrl: 'https://vehicle-cost-dev.gscode.co.kr',
  },
  {
    publishRequestId: 103,
    projectId: 3,
    appName: '인사 설문',
    version: 'v0.9.0',
    requester: CHOI,
    firstRelease: true,
    newDataSourceCount: 1,
    checkWarningCount: 0,
    status: 'PENDING',
    requestedAt: '2026-10-12T09:15:00+09:00',
    reviewer: null,
    reviewerComment: null,
    closedAt: null,
    changeLog: '부서별 설문 작성과 응답 집계',
    dataSources: [{ name: 'survey_response', isNew: true }],
    checks: [
      { summary: '코드 품질 · 보안 검사 통과', result: 'PASSED' },
      { summary: '체크리스트 통과', result: 'PASSED' },
      { summary: '테스트 18 / 18', result: 'PASSED' },
    ],
    aiReviewComments: [],
    devUrl: 'https://hr-survey-dev.gscode.co.kr',
  },
  {
    publishRequestId: 98,
    projectId: 4,
    appName: '주간 보고서',
    version: 'v1.0.0',
    requester: PARK,
    firstRelease: true,
    newDataSourceCount: 1,
    checkWarningCount: 0,
    status: 'APPROVED',
    requestedAt: '2026-10-07T10:20:00+09:00',
    reviewer: REVIEWER,
    reviewerComment: null,
    closedAt: '2026-10-08T14:05:00+09:00',
    changeLog: '팀별 주간 보고 작성과 취합',
    dataSources: [{ name: 'weekly_report', isNew: true }],
    checks: [
      { summary: '코드 품질 · 보안 검사 통과', result: 'PASSED' },
      { summary: '체크리스트 통과', result: 'PASSED' },
      { summary: '테스트 24 / 24', result: 'PASSED' },
    ],
    aiReviewComments: [],
    devUrl: 'https://weekly-report-dev.gscode.co.kr',
  },
  {
    publishRequestId: 95,
    projectId: 2,
    appName: '차량 비용 관리',
    version: 'v2.0.0',
    requester: LEE,
    firstRelease: false,
    newDataSourceCount: 1,
    checkWarningCount: 2,
    status: 'CHANGE_REQUIRED',
    requestedAt: '2026-10-05T16:30:00+09:00',
    reviewer: REVIEWER,
    reviewerComment: '정비 이력에 차량 번호가 그대로 보입니다. 가린 뒤 다시 요청해 주세요.',
    closedAt: '2026-10-06T09:50:00+09:00',
    changeLog: '정비 이력 화면 추가',
    dataSources: [
      { name: 'vehicle_master', isNew: false },
      { name: 'repair_history', isNew: true },
    ],
    checks: [
      { summary: '코드 품질 · 보안 검사 통과 (Medium 2)', result: 'WARNING' },
      { summary: '체크리스트 통과', result: 'PASSED' },
      { summary: '테스트 28 / 28', result: 'PASSED' },
    ],
    aiReviewComments: null,
    devUrl: 'https://vehicle-cost-dev.gscode.co.kr',
  },
  {
    publishRequestId: 91,
    projectId: 5,
    appName: '출장비 계산기',
    version: 'v0.3.0',
    requester: PARK,
    firstRelease: true,
    newDataSourceCount: 0,
    checkWarningCount: 0,
    status: 'REJECTED',
    requestedAt: '2026-10-02T13:00:00+09:00',
    reviewer: REVIEWER,
    reviewerComment: '사내 출장비 시스템과 기능이 겹칩니다.',
    closedAt: '2026-10-02T17:20:00+09:00',
    changeLog: '출장 일수와 지역으로 출장비 계산',
    dataSources: [],
    checks: [
      { summary: '코드 품질 · 보안 검사 통과', result: 'PASSED' },
      { summary: '체크리스트 통과', result: 'PASSED' },
      { summary: '테스트 6 / 6', result: 'PASSED' },
    ],
    aiReviewComments: [],
    devUrl: 'https://trip-expense-dev.gscode.co.kr',
  },
]

function toSummary(detail: ApprovalDetail): ApprovalSummary {
  return {
    publishRequestId: detail.publishRequestId,
    projectId: detail.projectId,
    appName: detail.appName,
    version: detail.version,
    requester: detail.requester,
    firstRelease: detail.firstRelease,
    newDataSourceCount: detail.newDataSourceCount,
    checkWarningCount: detail.checkWarningCount,
    status: detail.status,
    requestedAt: detail.requestedAt,
    reviewer: detail.reviewer,
    reviewerComment: detail.reviewerComment,
    closedAt: detail.closedAt,
  }
}

/** APR-01 승인 대기 중인 모든 요청. 오래 기다린 요청부터 보여 줍니다. */
export async function getPendingApprovals(): Promise<ApprovalSummary[]> {
  return DETAILS.filter((detail) => detail.status === 'PENDING')
    .map(toSummary)
    .sort((a, b) => a.requestedAt.localeCompare(b.requestedAt))
}

/** APR-01 처리가 끝난 요청(승인·보완 요청·반려). 최근에 처리한 요청부터 보여 줍니다. */
export async function getDecidedApprovals(): Promise<ApprovalSummary[]> {
  return DETAILS.filter((detail) => detail.status !== 'PENDING' && detail.status !== 'CANCELED')
    .map(toSummary)
    .sort((a, b) => (b.closedAt ?? '').localeCompare(a.closedAt ?? ''))
}

/** APR-02 승인 요청 상세. 없으면 null */
export async function getApproval(publishRequestId: number): Promise<ApprovalDetail | null> {
  return DETAILS.find((detail) => detail.publishRequestId === publishRequestId) ?? null
}

const DECISION_PATHS: Record<ReviewDecision, string> = {
  APPROVE: 'approve',
  REQUEST_CHANGES: 'request-changes',
  REJECT: 'reject',
}

/** APR-03 승인 · APR-04 보완 요청 · APR-05 반려. reason은 승인자 의견으로 저장합니다(2000자 이하). */
export function decide(
  publishRequestId: number,
  decision: ReviewDecision,
  reason?: string,
): Promise<ReviewResult> {
  return post<ReviewResult>(`/approvals/${publishRequestId}/${DECISION_PATHS[decision]}`, {
    reason,
  })
}
