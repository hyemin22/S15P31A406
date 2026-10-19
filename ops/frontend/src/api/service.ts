// 운영 관리(OPS-*) API.
// 백엔드 API가 아직 없어서, 디자인 프로토타입과 같은 표본 데이터를 돌려줍니다.
// API를 구현하면 함수 본문만 HTTP 호출로 바꾸고 화면 코드는 그대로 둡니다.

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
