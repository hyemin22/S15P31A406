// 배포 포털 문의 게시판(INQ-01~07, S15P31A406-434 · 490) API.
// 로그인한 사용자는 모두 문의를 보고(보안 사고 문의는 작성자 · 관리자만), 답은 작성자와 관리자, 닫기 · 고치기는 작성자, 처리는 관리자만 합니다.

import type { XBadgeColor } from '@/components/x'
import { get, getPage, patch, post, type Page } from './http'

export type InquiryCategory = 'SECURITY' | 'PLATFORM' | 'DATA' | 'OTHER'

export type InquiryType =
  | 'SECURITY_INCIDENT'
  | 'SECURITY_POLICY'
  | 'LOGIN_ACCESS'
  | 'APP_SETUP'
  | 'DEVELOP_CHECK'
  | 'DEV_DEPLOY'
  | 'PUBLISH_REVIEW'
  | 'APP_RUNTIME'
  | 'PLATFORM_POLICY'
  | 'DATA_CONNECTION'
  | 'DATA_PROVISION'
  | 'DATA_POLICY'
  | 'OTHER'
  | 'TRIAGE_NEEDED'

export type InquiryStatus = 'RECEIVED' | 'IN_PROGRESS' | 'NEED_INFO' | 'ANSWERED' | 'CLOSED'

export type InquirySource = 'MCP' | 'PORTAL'

export const INQUIRY_CATEGORIES: { value: InquiryCategory; text: string }[] = [
  { value: 'SECURITY', text: '보안' },
  { value: 'PLATFORM', text: '배포 플랫폼' },
  { value: 'DATA', text: '데이터' },
  { value: 'OTHER', text: '기타 · 분류 어려움' },
]

/** 문의 유형과 그 카테고리. 카테고리는 유형에서 정해집니다. */
export const INQUIRY_TYPES: { value: InquiryType; text: string; category: InquiryCategory }[] = [
  { value: 'SECURITY_INCIDENT', text: '보안 사고 · 접근 통제 이상', category: 'SECURITY' },
  { value: 'SECURITY_POLICY', text: '보안 검사 · 정책 질문', category: 'SECURITY' },
  { value: 'LOGIN_ACCESS', text: '로그인 · 접근', category: 'PLATFORM' },
  { value: 'APP_SETUP', text: '앱 생성 · 개발 준비', category: 'PLATFORM' },
  { value: 'DEVELOP_CHECK', text: '개발 · 검사', category: 'PLATFORM' },
  { value: 'DEV_DEPLOY', text: '확인용 배포', category: 'PLATFORM' },
  { value: 'PUBLISH_REVIEW', text: '공개 요청 · 심사', category: 'PLATFORM' },
  { value: 'APP_RUNTIME', text: '앱 실행 · 운영', category: 'PLATFORM' },
  { value: 'PLATFORM_POLICY', text: '플랫폼 정책 질문', category: 'PLATFORM' },
  { value: 'DATA_CONNECTION', text: '데이터 연결 오류', category: 'DATA' },
  { value: 'DATA_PROVISION', text: '데이터 제공 · 구조 문제', category: 'DATA' },
  { value: 'DATA_POLICY', text: '데이터 정책 질문', category: 'DATA' },
  { value: 'OTHER', text: '기타', category: 'OTHER' },
  { value: 'TRIAGE_NEEDED', text: '원인 · 담당 영역 확인 필요', category: 'OTHER' },
]

/** 상태 이름과 배지 색(GSC X): 접수 challenge · 처리 중 info · 추가 정보 요청 warning · 답변 완료 success · 종료 disabled */
export const INQUIRY_STATUS: Record<InquiryStatus, { label: string; color: XBadgeColor }> = {
  RECEIVED: { label: '접수', color: 'challenge' },
  IN_PROGRESS: { label: '처리 중', color: 'info' },
  NEED_INFO: { label: '추가 정보 요청', color: 'warning' },
  ANSWERED: { label: '답변 완료', color: 'success' },
  CLOSED: { label: '종료', color: 'disabled' },
}

export const INQUIRY_STATUSES = Object.keys(INQUIRY_STATUS) as InquiryStatus[]

/** 작성자 · 관리자만 보는 유형입니다. */
export const RESTRICTED_INQUIRY_TYPE: InquiryType = 'SECURITY_INCIDENT'

export function inquiryCategoryLabel(category: InquiryCategory): string {
  return INQUIRY_CATEGORIES.find((item) => item.value === category)?.text ?? category
}

export function inquiryTypeLabel(type: InquiryType): string {
  return INQUIRY_TYPES.find((item) => item.value === type)?.text ?? type
}

/** 문의 작성자 · 답한 사람. 사번 · 부서가 없으면 null입니다(S15P31A406-490). */
export interface InquiryMember {
  memberId: number
  name: string
  employeeNo: string | null
  department: string | null
}

/** 「이름(사번) / 부서」. 사번 · 부서가 없으면 그 부분을 뺍니다(운영 관리 담당자 표시와 같은 형식). */
export function inquiryMemberLabel(member: InquiryMember): string {
  const name = member.employeeNo ? `${member.name}(${member.employeeNo})` : member.name
  return member.department ? `${name} / ${member.department}` : name
}

/** INQ-02 문의 목록의 한 줄. inquiryId가 화면의 문의 번호입니다. */
export interface InquirySummary {
  inquiryId: number
  category: InquiryCategory
  inquiryType: InquiryType
  title: string
  status: InquiryStatus
  source: InquirySource
  project: { projectId: number; name: string } | null
  author: InquiryMember
  /** 답 수(관리자의 분류 · 상태 변경 기록은 빼고 셈) */
  replyCount: number
  lastRepliedAt: string | null
  createdAt: string
  updatedAt: string
}

export interface InquiryReply {
  replyId: number
  author: InquiryMember & { admin: boolean }
  content: string
  /** 관리자가 문의 유형 · 상태를 바꾸거나 작성자가 글을 고친 기록이면 true */
  system: boolean
  createdAt: string
}

/** INQ-01·03·04·05·06·07 문의 상세. duplicated는 접수(INQ-01)에만 있습니다. */
export interface InquiryDetail extends InquirySummary {
  content: string
  errorCode: string | null
  errorMessage: string | null
  closedAt: string | null
  /** 작성자가 마지막으로 글을 고친 일시. 고친 적이 없으면 null */
  editedAt: string | null
  portalUrl: string
  replies: InquiryReply[]
  duplicated?: boolean
}

export interface InquiryListQuery {
  mine?: boolean
  status?: InquiryStatus | null
  category?: InquiryCategory | null
  inquiryType?: InquiryType | null
  keyword?: string
  page?: number
  size?: number
}

export interface CreateInquiryBody {
  inquiryType: InquiryType
  title: string
  content: string
  projectId?: number | null
  errorCode?: string | null
  errorMessage?: string | null
}

export interface ProcessInquiryBody {
  status?: InquiryStatus
  inquiryType?: InquiryType
  reply?: string
}

/** INQ-02 문의 목록. 최근 변경순이고, mine이면 내가 올린 문의만 봅니다. 검색어는 제목 · 작성자 이름에서 찾습니다. */
export function listInquiries(query: InquiryListQuery = {}): Promise<Page<InquirySummary>> {
  const params = new URLSearchParams()
  if (query.mine) params.set('mine', 'true')
  if (query.status) params.set('status', query.status)
  if (query.category) params.set('category', query.category)
  if (query.inquiryType) params.set('inquiryType', query.inquiryType)
  if (query.keyword?.trim()) params.set('keyword', query.keyword.trim())
  if (query.page) params.set('page', String(query.page))
  if (query.size) params.set('size', String(query.size))
  const search = params.toString()
  return getPage<InquirySummary>(`/inquiries${search ? `?${search}` : ''}`)
}

/** INQ-03 문의 상세. 없거나 남이 쓴 보안 사고 문의면 ERR-INQ-01(404)입니다. */
export function getInquiry(inquiryId: number): Promise<InquiryDetail> {
  return get<InquiryDetail>(`/inquiries/${inquiryId}`)
}

/** INQ-01 문의 접수. 같은 문의가 이미 있으면 새로 만들지 않고 그 문의를 duplicated: true로 돌려줍니다. */
export function createInquiry(body: CreateInquiryBody): Promise<InquiryDetail> {
  return post<InquiryDetail>('/inquiries', body)
}

/**
 * INQ-07 문의 고치기(작성자, 종료 전). 보낸 값으로 모두 바꾸므로 선택 항목을 빼면 비웁니다.
 * 내 다른 열린 문의와 같아지면 ERR-INQ-05(409)이고 fields의 title 사유에 그 문의 번호가 있습니다.
 */
export function updateInquiry(inquiryId: number, body: CreateInquiryBody): Promise<InquiryDetail> {
  return patch<InquiryDetail>(`/inquiries/${inquiryId}`, body)
}

/** INQ-04 답 달기(작성자 · 관리자). 종료된 문의면 ERR-INQ-02(409)입니다. */
export function replyInquiry(inquiryId: number, content: string): Promise<InquiryDetail> {
  return post<InquiryDetail>(`/inquiries/${inquiryId}/replies`, { content })
}

/** INQ-05 문의 닫기(작성자). 종료하면 다시 열 수 없습니다. */
export function closeInquiry(inquiryId: number): Promise<InquiryDetail> {
  return post<InquiryDetail>(`/inquiries/${inquiryId}/close`)
}

/** INQ-06 관리자 문의 처리. 추가 정보 요청 · 답변 완료로 바꿀 때는 답이 있어야 합니다(ERR-INQ-03). */
export function processInquiry(
  inquiryId: number,
  body: ProcessInquiryBody,
): Promise<InquiryDetail> {
  return patch<InquiryDetail>(`/admin/inquiries/${inquiryId}`, body)
}
