// 운영 관리 관측 API(OPS-*). 운영 관리 API 명세서가 기준입니다.
// 운영 현황(OPS-09·01)은 실제 API를 부릅니다. 서비스 상세(OPS-10·02~05)는 아직 디자인 프로토타입의 표본 데이터이고,
// 상세 화면을 연결할 때(S15P31A406-186) 함수 본문을 HTTP 호출로 바꿉니다.
import { request } from '@/api/client'
import type { AppType, CurrentOperation, Env, Owner, PageResult } from '@/api/lifecycle'

/** 저장 상태(API 명세서 `AppStatus`) */
export type AppStatus = 'DEVELOPING' | 'OPERATING' | 'STOPPED' | 'ARCHIVED' | 'DISPOSED'

/** 헬스(API 명세서 `Health`). 해당 없음은 배포 없음, `STOPPED` 이후, 헬스체크를 하지 않는 정적 앱입니다. */
export type Health = 'STARTING' | 'HEALTHY' | 'UNHEALTHY' | 'UNKNOWN' | 'NOT_APPLICABLE'

/** OPS-09 운영 현황 요약. 카드 숫자는 모두 앱 개수입니다. */
export interface OverviewSummary {
  /** 폐기를 뺀 전체 = 가동 + 비활성 + 중지 */
  total: number
  running: { count: number; reviewing: number }
  unhealthy: { count: number; unknown: number }
  inactive: number
  stopped: { count: number; stopped: number; archived: number }
  /** 수집 공백일이 있어 현업자 알림·자동 중지를 건너뛰는 중인지. 공백일 조회가 실패하면 둘 다 null */
  lifecycleHalted: { halted: boolean | null; gapDates: string[] | null }
  checkedAt: string
}

/** 비활성 정보. 알림 전이면 notifiedOn·respondUntil·daysLeft가 null("알림 대기")입니다. */
export interface InactiveInfo {
  detectedOn: string | null
  notifiedOn: string | null
  respondUntil: string | null
  daysLeft: number | null
}

/** 목록 행의 환경 하나. CPU·메모리는 상한 대비 %이고, 정적 앱·메트릭 실패·`STOPPED` 이후는 null입니다. */
export interface EnvironmentSummary {
  env: Env
  health: Health
  cpuPercent: number | null
  memoryPercent: number | null
}

/** OPS-01 앱 목록의 한 행(앱 하나) */
export interface ServiceListItem {
  projectId: number
  name: string
  type: AppType
  status: AppStatus
  reviewing: boolean
  inactive: InactiveInfo | null
  currentOperation: CurrentOperation | null
  appHealth: Health
  /** 배포가 있는 환경만, PROD·DEV 순서 */
  environments: EnvironmentSummary[]
  lastAccessedAt: string | null
  owner: Owner
}

export type ServiceSort = 'lastAccessedAt' | 'name'

/** OPS-01 목록 조건. 빈 값은 조건을 걸지 않습니다. */
export interface ServiceListQuery {
  status: AppStatus[]
  types: AppType[]
  reviewing: boolean
  /** true면 비활성만, false면 비활성 제외 */
  inactive: boolean | null
  health: Health | null
  keyword: string
  sort: ServiceSort
  page: number
  size: number
}

/** OPS-09 운영 현황 요약 */
export async function getOverviewSummary(): Promise<OverviewSummary> {
  const body = await request<{ data: OverviewSummary }>('/api/v1/admin/services/summary')
  return body.data
}

/** OPS-01 앱 목록 */
export async function getServiceList(
  query: ServiceListQuery,
): Promise<PageResult<ServiceListItem>> {
  const params = new URLSearchParams({
    sort: query.sort,
    page: String(query.page),
    size: String(query.size),
  })
  if (query.status.length > 0) params.set('status', query.status.join(','))
  if (query.types.length > 0) params.set('type', query.types.join(','))
  if (query.reviewing) params.set('reviewing', 'true')
  if (query.inactive !== null) params.set('inactive', String(query.inactive))
  if (query.health) params.set('health', query.health)
  if (query.keyword) params.set('keyword', query.keyword)
  const body = await request<{ data: ServiceListItem[]; page: number; totalCount: number }>(
    `/api/v1/admin/services?${params}`,
  )
  return { items: body.data, page: body.page, totalCount: body.totalCount }
}

// 아래는 서비스 상세 화면이 아직 쓰는 표본 데이터입니다.

/** 헬스체크 판정. 3회 연속 실패하면 UNHEALTHY입니다. */
export type HealthStatus = 'HEALTHY' | 'UNHEALTHY'

export interface ServiceSummary {
  projectId: number
  name: string
  department: string
  ownerName: string
  health: HealthStatus
  cpuPercent: number
  memoryPercent: number
  errorCount24h: number
  dailyVisits: number
  lastAccessedAt: string | null
}

export interface ServiceOverview {
  totalCount: number
  healthyCount: number
  unhealthyCount: number
  inactiveCount: number
  checkedAt: string
}

export interface DailyVisit {
  date: string
  count: number
}

export interface ServiceError {
  occurredAt: string
  status: number
  message: string
}

export interface ResourceLimit {
  cpuRequest: number
  cpuLimit: number
  memoryRequestMib: number
  memoryLimitMib: number
  replicas: number
}

export interface ServiceDetail extends ServiceSummary {
  version: string
  domain: string
  weeklyUsers: number
  dailyVisitsLast7Days: DailyVisit[]
  recentErrors: ServiceError[]
  resourceLimit: ResourceLimit
}

const DEFAULT_LIMIT: ResourceLimit = {
  cpuRequest: 0.25,
  cpuLimit: 0.5,
  memoryRequestMib: 256,
  memoryLimitMib: 512,
  replicas: 1,
}

// 상세 화면에만 쓰는 표본 값 (버전, 서비스 주소)
const RELEASES: Record<number, { version: string; domain: string }> = {
  1: { version: 'v3.2.1', domain: 'data-api.gscode.co.kr' },
  2: { version: 'v1.2.3', domain: 'ai-portal.gscode.co.kr' },
  3: { version: 'v1.4.2', domain: 'lube-sales.gscode.co.kr' },
  4: { version: 'v1.0.0', domain: 'weekly-report.gscode.co.kr' },
}

const SERVICES: ServiceSummary[] = [
  {
    projectId: 1,
    name: '데이터 API',
    department: '법인영업팀',
    ownerName: '박민수',
    health: 'UNHEALTHY',
    cpuPercent: 91,
    memoryPercent: 77,
    errorCount24h: 1356,
    dailyVisits: 402,
    lastAccessedAt: '2026-10-13T11:19:00+09:00',
  },
  {
    projectId: 2,
    name: 'AI 포털',
    department: '영업기획팀',
    ownerName: '홍길동',
    health: 'HEALTHY',
    cpuPercent: 38,
    memoryPercent: 54,
    errorCount24h: 3,
    dailyVisits: 1245,
    lastAccessedAt: '2026-10-13T11:02:00+09:00',
  },
  {
    projectId: 3,
    name: '윤활유 판매 실적 보드',
    department: '윤활유사업팀',
    ownerName: '이영희',
    health: 'HEALTHY',
    cpuPercent: 21,
    memoryPercent: 40,
    errorCount24h: 0,
    dailyVisits: 312,
    lastAccessedAt: '2026-10-13T10:48:00+09:00',
  },
  {
    projectId: 4,
    name: '주간 실적 보고',
    department: '영업기획팀',
    ownerName: '홍길동',
    health: 'HEALTHY',
    cpuPercent: 2,
    memoryPercent: 18,
    errorCount24h: 0,
    dailyVisits: 0,
    lastAccessedAt: '2026-09-13T17:30:00+09:00',
  },
]

/** OPS-01 전체 서비스 목록 */
export async function getServices(): Promise<ServiceSummary[]> {
  return SERVICES.map((service) => ({ ...service }))
}

/** OPS-01 운영 현황 요약 */
export async function getServiceOverview(): Promise<ServiceOverview> {
  return {
    totalCount: 20,
    healthyCount: 19,
    unhealthyCount: 1,
    inactiveCount: 3,
    checkedAt: '2026-10-13T11:20:00+09:00',
  }
}

/** OPS-02~05 서비스 상세 (상태, 리소스, 오류, 활용도). 없는 서비스면 null입니다. */
export async function getServiceDetail(projectId: number): Promise<ServiceDetail | null> {
  const summary = SERVICES.find((service) => service.projectId === projectId)
  const release = RELEASES[projectId]
  if (!summary || !release) {
    return null
  }

  return {
    ...summary,
    ...release,
    weeklyUsers: 402,
    dailyVisitsLast7Days: [
      { date: '2026-10-07', count: 380 },
      { date: '2026-10-08', count: 402 },
      { date: '2026-10-09', count: 395 },
      { date: '2026-10-10', count: 410 },
      { date: '2026-10-11', count: 120 },
      { date: '2026-10-12', count: 98 },
      { date: '2026-10-13', count: 402 },
    ],
    recentErrors: [
      {
        occurredAt: '2026-10-13T11:19:52+09:00',
        status: 503,
        message: 'GET /api/v1/sales upstream timeout',
      },
      {
        occurredAt: '2026-10-13T11:19:48+09:00',
        status: 500,
        message: 'GET /api/v1/sales NullPointerException',
      },
      {
        occurredAt: '2026-10-13T11:19:31+09:00',
        status: 503,
        message: 'GET /health 3회 연속 실패',
      },
    ],
    resourceLimit: { ...DEFAULT_LIMIT },
  }
}
