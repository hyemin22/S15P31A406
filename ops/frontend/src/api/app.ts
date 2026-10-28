// 앱 관리(ADM-05)의 전체 앱 목록 API(PROJ-11). 플랫폼 API 명세서의 PROJ가 기준입니다(docs/wiki/02-architecture/api-spec.md).
// 배포 플랫폼 백엔드의 API지만 운영 관리 주소의 같은 경로를 Gateway가 배포 플랫폼 백엔드로 보내므로 상대 경로로 부릅니다
// (S15P31A406-306, docs/conventions/api.md §1). 로그인 토큰도 같은 플랫폼 JWT입니다.
import { request } from '@/api/client'

/** 대시보드(PROJ-08)와 같은 기준의 진행 단계 */
export type AppStage = 'DEVELOPING' | 'PENDING_REVIEW' | 'OPERATING' | 'STOPPED'
export const APP_STAGES: readonly AppStage[] = [
  'DEVELOPING',
  'PENDING_REVIEW',
  'OPERATING',
  'STOPPED',
]

export type AppCategory = 'DASHBOARD' | 'ETC'
export const APP_CATEGORY_LABELS: Record<AppCategory, string> = {
  DASHBOARD: '대시보드',
  ETC: '기타',
}

/** 최근 변경순(기본)과 이름순 */
export type AppSort = 'UPDATED' | 'NAME'
export const APP_SORTS: readonly AppSort[] = ['UPDATED', 'NAME']

/** PROJ-11 전체 앱 목록의 한 줄 */
export interface AdminApp {
  projectId: number
  name: string
  domain: string
  category: AppCategory
  status: 'DEVELOPING' | 'OPERATING' | 'STOPPED' | 'ARCHIVED' | 'DISPOSED'
  stage: AppStage
  /** 개발 환경에 배포된 이미지가 있으면 true. 만드는 중인 앱을 「확인용 배포 완료」로 보여 줍니다. */
  devDeployed: boolean
  owner: { memberId: number; name: string }
  /** GitLab 주소를 뺀 저장소 경로와 웹 주소. 저장소 연결 전이면 null입니다. */
  repoUrl: string | null
  repoWebUrl: string | null
  createdAt: string
  updatedAt: string
}

export interface AdminAppQuery {
  keyword: string
  stage: AppStage | null
  category: AppCategory | null
  sort: AppSort
  page: number
  size: number
}

export interface AdminAppPage {
  items: AdminApp[]
  page: number
  totalCount: number
}

/** PROJ-11 전체 앱 목록(관리자). 담당 현업자와 상관없이 삭제되지 않은 앱을 이름·도메인·담당자로 찾습니다. */
export async function getAdminApps(query: AdminAppQuery): Promise<AdminAppPage> {
  const params = new URLSearchParams({
    sort: query.sort,
    page: String(query.page),
    size: String(query.size),
  })
  if (query.keyword) params.set('keyword', query.keyword)
  if (query.stage) params.set('stage', query.stage)
  if (query.category) params.set('category', query.category)
  const body = await request<{ data: AdminApp[]; page: number; totalCount: number }>(
    `/api/v1/admin/projects?${params}`,
  )
  return { items: body.data, page: body.page, totalCount: body.totalCount }
}
