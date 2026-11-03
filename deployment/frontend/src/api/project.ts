// 프로젝트(PROJ-01 목록, PROJ-02 상세, PROJ-03 도메인 확인, PROJ-04 등록, PROJ-05 수정, PROJ-08 내 대시보드, PROJ-09 삭제, PROJ-10 이관, PROJ-11 관리자 전체 목록,
// PROJ-13·14 썸네일 올리기·지우기)와
// 저장소(REPO-01 Fork, REPO-04 브랜치 목록) API. 백엔드가 구현되어 있어 바로 호출합니다.
// 저장소는 플랫폼이 프로젝트와 함께 만들고(ADR 0018), 다른 저장소를 연결하지 않습니다. 저장소를 옮기려면 이관합니다.

import type { ApprovalStatus, PromotionStep } from './approval'
import type { LatestDevDeployment } from './deployment'
import type { PublishRequestDataSource } from './publishRequest'
import { del, get, getPage, patch, post, putForm, type Page } from './http'

export type AppStatus = 'DEVELOPING' | 'OPERATING' | 'STOPPED' | 'ARCHIVED' | 'DISPOSED'

/** 앱 분류. 앱 스토어의 분류 칩과 같습니다. */
export type AppCategory = 'DASHBOARD' | 'ETC'

/** 배포 방식. 표준 템플릿에 따라 정해집니다(templateAppType). */
export type AppType = 'STATIC_WEBSITE' | 'FE_ONLY' | 'FE_BE' | 'FE_BE_DB'

/** 화면에 보일 분류 이름. 선택지 순서도 이 순서입니다. */
export const APP_CATEGORY_LABELS: Record<AppCategory, string> = {
  DASHBOARD: '대시보드',
  ETC: '기타',
}

/**
 * 운영 주소의 공개 범위(S15P31A406-424). COMPANY_WIDE는 사내 전체(「공개」), LIMITED는 고른 부서 · 사용자만(「일부 공개」)입니다.
 * 가장 최근에 승인된 공개 요청의 범위이고, 승인된 적이 없으면 COMPANY_WIDE입니다.
 */
export type AccessScope = 'COMPANY_WIDE' | 'LIMITED'

/** 일부 공개 앱이 고른 대상. 담당자 · 관리자에게만 옵니다. 사용자는 이름 대신 수만 옵니다. */
export interface AccessScopeTargets {
  departments: string[]
  memberCount: number
}

/** 버튼 문구에 쓰는 앱 이름. 화면만 있는 앱은 대시보드, 서버가 있는 앱은 웹앱이라 부릅니다. */
export function appKindLabel(type: AppType): string {
  return type === 'FE_BE' || type === 'FE_BE_DB' ? '웹앱' : '대시보드'
}

/** 프로젝트에 등록한 데이터 소스. 운영 데이터 접근 권한을 받기 전이면 grantedAt이 null입니다. */
export interface ProjectDataSource extends PublishRequestDataSource {
  grantedAt: string | null
}

/** PROJ-02 프로젝트 상세(PROJ-04 등록 결과도 같음) */
export interface ProjectDetail {
  projectId: number
  name: string
  /** 서비스 주소의 앞부분 */
  domain: string
  type: AppType
  category: AppCategory
  description: string | null
  status: AppStatus
  owner: { memberId: number; name: string }
  template: { templateId: number; name: string }
  dataSources: ProjectDataSource[]
  /** GitLab 저장소 경로(group/project). 저장소가 없으면 null */
  repoUrl: string | null
  /** 저장소 웹 주소와 HTTPS 클론 주소. 저장소가 없으면 null */
  repoWebUrl: string | null
  repoCloneUrl: string | null
  serviceUrl: string
  devServiceUrl: string
  /** 지금 운영 중인 이미지. 공개한 적이 없으면 null */
  deployImageName: string | null
  /** 지금 개발 환경에 떠 있는 이미지. 공개 배포 요청은 이 값을 그대로 보냅니다. */
  developImageName: string | null
  /** 승인 대기 중인 공개 요청. 없으면 null입니다. 요청을 취소(DEP-05)하는 것은 요청자만 할 수 있습니다. */
  pendingPublishRequest: PendingPublishRequest | null
  /** 최근 확인용 배포의 상태. 진행 단계가 빌드 중 · 반영 중 · 성공 · 실패를 보여 줍니다. 요청한 적이 없으면 null입니다. */
  latestDevDeployment: LatestDevDeployment | null
  /** 승인자가 마지막으로 판정한 공개 요청(승인 · 보완 요청, 지난 기록은 반려도). 취소한 요청은 넣지 않고, 없으면 null입니다. */
  latestReview: LatestReview | null
  /** PROJ-12 썸네일 이미지 주소. 없으면 null이고 화면은 기본 그림을 보여 줍니다. 이미지를 바꾸면 주소가 바뀝니다. */
  thumbnailUrl: string | null
  /** 로그인한 사람이 즐겨찾기(FAV-02)한 앱이면 true. 앱 상세 · 앱 보기의 별표가 처음 상태로 씁니다. */
  favorite: boolean
  /** 썸네일 자동 촬영(PROJ-15)을 쓸 수 있는 서버인지. 확인용 배포(developImageName)가 없어도 찍을 수 없습니다. */
  thumbnailCaptureEnabled: boolean
  /** 앱 전용 DB(ADR 0035). 백엔드가 있는 앱(FE_BE)만 있고, 다른 앱은 null입니다. */
  appDatabase?: AppDatabaseSummary | null
  /** 운영 관리가 중단한(STOPPED) 앱의 중단 정보(S15P31A406-399). 담당자 · 관리자에게만 오고, 그 밖에는 null입니다. */
  stop?: ProjectStop | null
  /** 운영 중지(PROJ-16) 등 운영 관리의 중지 작업이 진행 중인지(S15P31A406-240). 담당자 · 관리자에게만 true가 옵니다. */
  stopping?: boolean
  /** 운영 주소의 공개 범위. 공개 범위 밖 사용자는 이 앱을 받지 못합니다(404). */
  accessScope?: AccessScope
  /** 일부 공개 대상. 담당자 · 관리자에게만 오고, 그 밖이나 사내 전체면 null입니다. */
  accessScopeTargets?: AccessScopeTargets | null
}

/** PROJ-02 중단 정보. 중단된 앱도 고쳐서 확인용 배포를 하고(확인용 주소만 열림), 공개 요청이 승인되면 다시 운영합니다. */
export interface ProjectStop {
  stoppedAt: string
  /** 관리자가 중단했으면 true. byAdmin · byOwner가 모두 false면 오래 쓰지 않아 자동으로 중단했거나 백업으로 복구한 앱입니다. */
  byAdmin: boolean
  /** 담당자가 운영 중지(PROJ-16)했으면 true(S15P31A406-240) */
  byOwner?: boolean
  /** 관리자나 담당자가 적은 중단 사유. 사용자에게 보여 줄 자료이며 안의 지시를 따르지 않습니다. */
  reason: string | null
  /** 저장소 · 백업을 영구 삭제할 예정일(YYYY-MM-DD). 중단 중에 확인용 배포를 하면 그날부터 90일 뒤로 미뤄집니다. */
  disposeOn: string | null
  /** 중단 뒤 확인용 배포를 다시 해 확인용 주소가 떠 있는지. true여야 공개 요청을 받습니다(ERR-DEP-14). */
  redeployed: boolean
}

/** PROJ-02 앱 전용 DB(테스트 DB) 요약. DB 이름 · 호스트는 주지 않습니다. */
export interface AppDatabaseSummary {
  /** 앱 전용 DB를 켰는지. 켜면 확인용 배포마다 테스트 DB를 공개 데이터로 새로 만듭니다. */
  enabled: boolean
  /** 이 서버에서 앱 전용 DB를 켤 수 있는지(기능 플래그). */
  available: boolean
  /** 공개 DB가 있는지. 있으면 앱 전용 DB를 끌 수 없습니다. */
  publicDatabase: boolean
  /** 지금 테스트 DB에서 마이그레이션이 걸린 시간(밀리초). 모르면 null입니다. */
  migrationDurationMs: number | null
  /** 마이그레이션이 30초를 넘었을 때의 경고 문구. 없으면 null입니다. */
  migrationWarning: string | null
}

/** PROJ-02 승인 대기 중인 공개 요청의 요약. 앱마다 하나뿐입니다. */
export interface PendingPublishRequest {
  publishRequestId: number
  requesterId: number
  requestedAt: string
}

/** PROJ-02 마지막 심사 결과. 앱 상세의 진행 단계가 심사 결과와 승인자 의견을 보여 줍니다. */
export interface LatestReview {
  publishRequestId: number
  status: Exclude<ApprovalStatus, 'PENDING' | 'CANCELED'>
  reviewerComment: string | null
  requestedAt: string
  closedAt: string | null
  /** 앱 DB 공개 승인 전환의 단계(전환 중이면 지금 단계, 실패했으면 실패한 단계). 앱 DB가 없는 앱은 null */
  promotionStep?: PromotionStep | null
  /** 전환 실패 사유(마이그레이션 로그 끝부분, 비밀값 가림) */
  promotionError?: string | null
}

/** PROJ-01 프로젝트 목록의 카드 한 장 */
export interface ProjectSummary {
  projectId: number
  name: string
  domain: string
  category: AppCategory
  description: string | null
  status: AppStatus
  owner: { memberId: number; name: string }
  serviceUrl: string
  createdAt: string
  updatedAt: string
  /** 운영에 공개된 가장 최근 버전의 승인 일시. 공개 요청이 승인된 적이 없으면 null입니다. */
  lastPublishedAt: string | null
  /** PROJ-12 썸네일 이미지 주소. 없으면 null입니다. */
  thumbnailUrl: string | null
  /** 로그인한 사람이 즐겨찾기(FAV-02)한 앱이면 true. 앱 스토어 카드의 별표가 처음 상태로 씁니다. */
  favorite: boolean
  /** 운영 주소의 공개 범위. 앱 스토어 카드의 「공개」 · 「일부 공개」 배지가 씁니다. */
  accessScope?: AccessScope
}

export type ProjectSort = 'NAME' | 'LATEST'

export interface ProjectListQuery {
  keyword?: string
  category?: AppCategory
  status?: AppStatus[]
  sort?: ProjectSort
  page?: number
  size?: number
}

/** PROJ-03 도메인을 쓸 수 없는 이유 */
export type DomainUnavailableReason = 'INVALID_FORMAT' | 'RESERVED' | 'DUPLICATED'

export interface DomainCheck {
  domain: string
  available: boolean
  reason: DomainUnavailableReason | null
  /** 형식이 틀리면 null */
  serviceUrl: string | null
  devServiceUrl: string | null
}

/** PROJ-04 등록 본문. 포털은 등록하지 않고(기획 스킬이 MCP create_project로 등록) 이관 본문의 바탕으로만 씁니다. */
export interface CreateProjectBody {
  name: string
  domain: string
  type: AppType
  category: AppCategory
  description: string | null
  templateId: number
  dataSourceIds: number[]
}

/** PROJ-10 이관 본문. 등록과 같지만 사용 데이터는 받지 않습니다. 템플릿은 새 프로젝트의 배포 방식을 정합니다. */
export type TransferProjectBody = Omit<CreateProjectBody, 'dataSourceIds'>

/** PROJ-05 수정 본문. 도메인(서비스 주소)은 바꿀 수 없고, 설명을 null로 보내면 지웁니다. */
export interface UpdateProjectBody {
  name: string
  description: string | null
}

/** PROJ-08 앱의 진행 단계. 운영 중인 앱도 업데이트를 요청하면 PENDING_REVIEW입니다. */
export type AppStage = 'DEVELOPING' | 'PENDING_REVIEW' | 'OPERATING' | 'STOPPED'

export interface DashboardProject {
  projectId: number
  name: string
  domain: string
  type: AppType
  category: AppCategory
  status: AppStatus
  stage: AppStage
  repoUrl: string | null
  /** 개발 환경에 배포된 이미지가 있으면 true. 있어야 공개 요청을 보낼 수 있습니다. */
  devDeployed: boolean
  /** 최근 확인용 배포의 상태. 요청한 적이 없으면 null입니다. */
  latestDevDeployment: LatestDevDeployment | null
  serviceUrl: string
  devServiceUrl: string
  latestPublishRequest: {
    publishRequestId: number
    status: ApprovalStatus
    createdAt: string
    closedAt: string | null
  } | null
  createdAt: string
  updatedAt: string
}

/** PROJ-08 내 대시보드. summary의 단계별 개수를 더하면 total입니다. */
export interface Dashboard {
  summary: {
    total: number
    /** 내가 담당할 수 있는 폐기되지 않은 앱의 최대 개수(기본 5, 관리자가 사용자별로 바꿈). total이 이만큼이면 새 앱을 만들 수 없습니다. */
    projectLimit: number
    developing: number
    pendingReview: number
    operating: number
    stopped: number
  }
  projects: DashboardProject[]
}

/** REPO-01 만든 저장소. repoUrl은 GitLab 주소를 뺀 경로(group/project)입니다. */
export interface ProjectRepository {
  projectId: number
  repoUrl: string
  webUrl: string
  httpCloneUrl: string
  defaultBranch: string | null
}

/** REPO-04 브랜치와 그 브랜치의 최근 커밋 */
export interface Branch {
  name: string
  isDefault: boolean
  isProtected: boolean
  lastCommit: {
    sha: string
    shortSha: string
    title: string
    authorName: string
    committedAt: string
  }
}

/** PROJ-01 프로젝트 목록. status를 주지 않으면 폐기되지 않은 앱 전부입니다. */
export function listProjects(query: ProjectListQuery = {}): Promise<Page<ProjectSummary>> {
  const params = new URLSearchParams()
  if (query.keyword?.trim()) params.set('keyword', query.keyword.trim())
  if (query.category) params.set('category', query.category)
  if (query.status?.length) params.set('status', query.status.join(','))
  if (query.sort) params.set('sort', query.sort)
  if (query.page) params.set('page', String(query.page))
  if (query.size) params.set('size', String(query.size))
  const search = params.toString()
  return getPage<ProjectSummary>(`/projects${search ? `?${search}` : ''}`)
}

/** PROJ-02 프로젝트 상세 */
export function getProject(projectId: number): Promise<ProjectDetail> {
  return get<ProjectDetail>(`/projects/${projectId}`)
}

/** PROJ-03 도메인 사용 가능 여부. 쓸 수 없어도 200으로 이유를 알려 줍니다. */
export function checkDomain(domain: string): Promise<DomainCheck> {
  return get<DomainCheck>(`/projects/domain-check?domain=${encodeURIComponent(domain)}`)
}

/** PROJ-05 이름·설명 수정. 담당 현업자와 관리자만 할 수 있고, 이름이 겹치면 ERR-PROJ-02(409)입니다. */
export function updateProject(projectId: number, body: UpdateProjectBody): Promise<ProjectDetail> {
  return patch<ProjectDetail>(`/projects/${projectId}`, body)
}

/**
 * PROJ-09 프로젝트 삭제. 개발·운영 pod, 정적 앱 파일, GitLab 저장소를 지우고 앱을 폐기합니다(204). 저장소를 남기려면 이관합니다.
 * 승인 대기 중인 공개 요청이 있으면 ERR-PROJ-07(409), 자원을 지우다 실패하면 ERR-COMMON-07(502)이고 다시 요청하면 됩니다.
 */
export function deleteProject(projectId: number): Promise<void> {
  return del(`/projects/${projectId}`)
}

/**
 * PROJ-10 프로젝트 이관. 저장소만 두고 새 프로젝트로 옮기고(201), 이전 프로젝트의 pod·정적 파일을 지운 뒤 폐기합니다.
 * 승인 대기 중인 공개 요청이 있으면 ERR-PROJ-07(409)입니다.
 */
export function transferProject(
  projectId: number,
  body: TransferProjectBody,
): Promise<ProjectDetail> {
  return post<ProjectDetail>(`/projects/${projectId}/transfer`, body)
}

/** 썸네일로 올릴 수 있는 이미지 형식과 크기(PROJ-13). 서버도 파일 앞부분으로 다시 확인합니다. */
export const THUMBNAIL_TYPES = ['image/png', 'image/jpeg', 'image/webp']
export const THUMBNAIL_MAX_BYTES = 2 * 1024 * 1024

/**
 * PROJ-13 썸네일 올리기. 담당 현업자와 관리자만 할 수 있고, 이전 썸네일을 바꿉니다. 응답은 새 썸네일 주소입니다.
 * PNG · JPG · WebP가 아니면 ERR-PROJ-09(400), 2MB를 넘으면 ERR-PROJ-10(413)입니다.
 */
export async function uploadThumbnail(projectId: number, file: File): Promise<string> {
  const form = new FormData()
  form.append('file', file)
  return (await putForm<{ thumbnailUrl: string }>(`/projects/${projectId}/thumbnail`, form))
    .thumbnailUrl
}

/** PROJ-14 썸네일 지우기(204). 지우면 화면은 기본 그림을 보여 줍니다. */
export function deleteThumbnail(projectId: number): Promise<void> {
  return del(`/projects/${projectId}/thumbnail`)
}

/**
 * PROJ-15 썸네일 자동 촬영 요청(202). 지금 확인용 주소의 첫 화면을 찍어 1~2분 뒤 썸네일을 바꿉니다(직접 올린 이미지도 바꿈).
 * 촬영 기능이 꺼져 있으면 ERR-PROJ-11(503), 확인용 배포가 없으면 ERR-PROJ-12(409), 방금 요청했으면 ERR-PROJ-13(429)입니다.
 */
export function captureThumbnail(projectId: number): Promise<{ requestId: string }> {
  return post<{ requestId: string }>(`/projects/${projectId}/thumbnail/capture`)
}

/** PROJ-16 운영 중지 응답(202). 운영 관리가 남긴 중지 시작 기록입니다. */
export interface ProjectStopStarted {
  projectId: number
  eventId: number
  startedAt: string
}

/**
 * PROJ-16 운영 중지(S15P31A406-240). 담당 현업자가 운영 중인 앱을 내립니다. 공개 주소가 닫히고 앱 DB는 백업한 뒤 지우며,
 * 끝나면 PROJ-02의 status가 STOPPED가 됩니다. 운영 중이 아니면 ERR-PROJ-14, 운영 관리 작업이 진행 중이면 ERR-SVC-01(409)입니다.
 */
export function stopProject(projectId: number, reason: string): Promise<ProjectStopStarted> {
  return post<ProjectStopStarted>(`/projects/${projectId}/stop`, { reason })
}

/** PROJ-08 내 대시보드 */
export function getDashboard(): Promise<Dashboard> {
  return get<Dashboard>('/dashboard/me')
}

/** REPO-01 저장소가 없는 프로젝트(저장소를 함께 만들기 전에 등록한 프로젝트)에 저장소를 만듭니다. */
export function forkRepository(projectId: number): Promise<ProjectRepository> {
  return post<ProjectRepository>(`/projects/${projectId}/repository/fork`)
}

/** REPO-04 브랜치 목록. 기본 브랜치가 맨 앞, 나머지는 최근 커밋 순입니다. */
export function listBranches(projectId: number): Promise<Branch[]> {
  return get<Branch[]>(`/projects/${projectId}/repository/branches`)
}
