// 운영 관리 관측 API(OPS-*). 운영 관리 API 명세서가 기준입니다.
import { request } from '@/api/client'
import type {
  AppType,
  CurrentOperation,
  Env,
  FailedStep,
  Operation,
  Owner,
  PageResult,
} from '@/api/lifecycle'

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
  /** 앱 데이터를 저장하는 앱인지. 앱 DB를 쓰는 앱도 type은 FE_BE입니다(S15P31A406-476). */
  usesAppDatabase: boolean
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
  /** 서비스 이름이나 담당자 이름·사번의 일부 */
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

/** 정리 단계(API 명세서 `Stage`). `ACTIVE`·`INACTIVE`는 가동 상태에서 계산합니다. `ARCHIVED`는 정리 2단계 전에 보관된 앱만 있습니다. */
export type Stage = 'ACTIVE' | 'INACTIVE' | 'STOPPED' | 'ARCHIVED' | 'DISPOSED'

/** 백업 대상(기능 명세서 9.3.5). `NONE`이면 백업이 없습니다. */
export type BackupTarget = 'NONE' | 'SHARED_DB_TABLES' | 'POD_DB' | 'APP_DB'

/** 요청한 사람이 지금 할 수 있는 동작. 승인자는 항상 빈 배열입니다. */
export type AppAction = 'STOP' | 'RESTART' | 'RESTORE' | 'DELETE' | 'EXTEND' | 'CHANGE_OWNER'

/** OPS-10 상세의 환경 패널 하나 */
export interface EnvironmentDetail {
  env: Env
  /** 배포 산출물(컨테이너 앱은 이미지, 정적 앱은 OCI 아티팩트) */
  artifact: string
  health: Health
  lastHealthyAt: string | null
  url: string
  /** 배포 플랫폼에서 받음. 배포 플랫폼이 모르거나 호출이 실패하면 null */
  lastDeployedAt: string | null
}

/** OPS-10 상세의 정리 박스 */
export interface LifecycleBox {
  stage: Stage
  /** 단계 진입일(미접속이면 중단 예고 시작일) */
  enteredOn: string | null
  /** 중단 예정일 / 삭제 예정일 / 이전 백업 만료일. 가동 중이거나 예고 전이면 null */
  nextStageOn: string | null
  daysLeft: number | null
  notifiedOn: string | null
  respondUntil: string | null
  backupTarget: BackupTarget
  latestBackup: { key: string; createdAt: string } | null
  autoStopHalted: boolean
}

/** 가장 최근에 끝난 작업. 실패했으면 failedStep에 단계, detail에 원인이 있습니다. */
export interface LastOperation {
  operation: Operation
  status: 'SUCCEEDED' | 'FAILED'
  failedStep: FailedStep | null
  detail: string | null
  finishedAt: string
}

/** OPS-10 앱 상세 */
export interface ServiceDetail {
  projectId: number
  name: string
  type: AppType
  status: AppStatus
  reviewing: boolean
  owner: Owner
  domain: string
  repoUrl: string | null
  template: { templateId: number; name: string }
  lastAccessedAt: string | null
  expiresAt: string | null
  createdAt: string | null
  /** 배포가 있는 환경만, PROD·DEV 순서 */
  environments: EnvironmentDetail[]
  lifecycle: LifecycleBox
  currentOperation: CurrentOperation | null
  lastOperation: LastOperation | null
  allowedActions: AppAction[]
}

/** OPS-02 환경 하나의 헬스 */
export interface EnvironmentHealth {
  env: Env
  health: Health
  consecutiveFailures: number
  lastCheckedAt: string | null
  lastHealthyAt: string | null
  changedAt: string | null
  /** 기동 중일 때 기동 유예(5분)가 끝나는 시각 */
  startingUntil: string | null
}

/** OPS-02 헬스 조회 */
export interface ServiceHealth {
  projectId: number
  type: AppType
  appHealth: Health
  environments: EnvironmentHealth[]
}

/** OPS-03 조회 범위. 점 간격은 1분·5분·30분입니다. */
export type MetricsRange = '1h' | '24h' | '7d'

/** 한 시각의 성능 지표. 데이터가 없는 구간은 null입니다. */
export interface MetricsPoint {
  at: string
  requestsPerSecond: number | null
  avgResponseMs: number | null
  cpuMillicores: number | null
  memoryMiB: number | null
}

/** OPS-03 성능 지표. points는 pod 값을 더한 앱 합계이고, pods의 점은 points와 같은 시각입니다. */
export interface ServiceMetrics {
  env: Env
  range: MetricsRange
  /** pod 하나의 상한(배포 플랫폼에서 받음). 배포 설정에 없거나 호출이 실패하면 null */
  limits: { cpuMillicores: number; memoryMiB: number } | null
  points: MetricsPoint[]
  /** pod 이름 순. 지표에 pod 태그가 없으면 pod가 null인 항목 하나 */
  pods: { pod: string | null; points: MetricsPoint[] }[]
}

/** 오류 로그의 출처 */
export type ErrorLogSource = 'FE' | 'BE'

/** OPS-04 오류. 5xx 건수·오류 로그 건수·오류 로그 중 일부만 실패하면 실패한 쪽을 비우고 warnings로 알립니다. */
export interface ServiceErrors {
  env: Env
  range: MetricsRange
  /** 기간 안의 5xx 건수. 백엔드가 없는 앱이거나 건수 조회가 실패하면 null */
  total5xx: number | null
  /** 기간 안의 상태 코드별 5xx 건수(0건인 코드는 빠짐). total5xx가 null이면 null */
  total5xxByStatus: Record<string, number> | null
  /** 점 간격마다의 5xx 건수와 상태 코드별 건수(오래된 순). 백엔드가 없는 앱이거나 건수 조회가 실패하면 빈 목록 */
  points: { at: string; count: number; byStatus: Record<string, number> }[]
  /** 기간 안의 오류 로그(ERROR) 건수. 건수 조회가 실패하면 null */
  totalErrorLogs: number | null
  /** 점 간격마다의 오류 로그 건수(points와 같은 시각). 건수 조회가 실패하면 빈 목록 */
  errorLogPoints: { at: string; count: number }[]
  /** 최근 오류 로그(최신순 최대 50건) */
  recentErrors: { at: string; source: ErrorLogSource; message: string }[]
  /** 실패한 쪽(5xx 건수·오류 로그 건수·오류 로그)과 안내 */
  warnings: { source: 'COUNTS' | 'LOG_COUNTS' | 'LOGS'; message: string }[]
}

/** 활용도 조회 범위. 오늘(KST)을 포함한 일수입니다. */
export type UsageRange = '7d' | '30d' | '90d'

/** OPS-05 활용도. 관리자·승인자의 접속은 빠져 있습니다. */
export interface ServiceUsage {
  range: UsageRange
  /** 고른 환경. null이면 DEV·PROD 합산 */
  env: Env | null
  /** 기간과 상관없는 마지막 접속. 없으면 null */
  lastAccessedAt: string | null
  /** 기간 안의 서로 다른 사용자 수(일별 userCount의 합이 아님) */
  totalUsers: number
  /** 기간의 모든 날(오래된 순). 접속이 없는 날은 0 */
  days: { date: string; userCount: number }[]
}

/** OPS-10 앱 상세 */
export async function getServiceDetail(projectId: number): Promise<ServiceDetail> {
  const body = await request<{ data: ServiceDetail }>(`/api/v1/admin/services/${projectId}`)
  return body.data
}

/** OPS-02 헬스 조회 */
export async function getServiceHealth(projectId: number): Promise<ServiceHealth> {
  const body = await request<{ data: ServiceHealth }>(`/api/v1/services/${projectId}/health`)
  return body.data
}

/** OPS-03 성능 지표. 백엔드가 있는 앱(`FE_BE`·`FE_BE_DB`)만 부릅니다. */
export async function getServiceMetrics(
  projectId: number,
  env: Env,
  range: MetricsRange,
): Promise<ServiceMetrics> {
  const params = new URLSearchParams({ env, range })
  const body = await request<{ data: ServiceMetrics }>(
    `/api/v1/services/${projectId}/metrics?${params}`,
  )
  return body.data
}

/** OPS-04 오류(5xx 건수 추이, 오류 로그 건수 추이, 최근 오류 로그) */
export async function getServiceErrors(
  projectId: number,
  env: Env,
  range: MetricsRange,
): Promise<ServiceErrors> {
  const params = new URLSearchParams({ env, range })
  const body = await request<{ data: ServiceErrors }>(
    `/api/v1/services/${projectId}/errors?${params}`,
  )
  return body.data
}

/**
 * OPS-05 활용도(관리자·승인자)
 *
 * @param env 환경. null이면 DEV·PROD 합산
 */
export async function getServiceUsage(
  projectId: number,
  range: UsageRange,
  env: Env | null,
): Promise<ServiceUsage> {
  const params = new URLSearchParams({ range })
  if (env) params.set('env', env)
  const body = await request<{ data: ServiceUsage }>(
    `/api/v1/services/${projectId}/usage?${params}`,
  )
  return body.data
}

/** OPS-12 담당 현업자 변경 결과 */
export interface OwnerChanged {
  projectId: number
  owner: Owner
}

/** OPS-12 담당 현업자 변경(관리자). 배포 플랫폼의 담당자도 함께 바꿉니다(S15P31A406-237). */
export async function changeOwner(projectId: number, ownerId: number): Promise<OwnerChanged> {
  const body = await request<{ data: OwnerChanged }>(`/api/v1/admin/services/${projectId}/owner`, {
    method: 'PATCH',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ ownerId }),
  })
  return body.data
}
