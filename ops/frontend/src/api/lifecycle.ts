// 비활성 서비스 정리(LC-*)와 정리 작업·이력(OPS-06, OPS-07, OPS-11) API. 운영 관리 API 명세서가 기준입니다.
import { request } from '@/api/client'

/** 정리 단계(ADR 0033: 중지 → 30일 뒤 폐기). 비활성은 파생 상태, 나머지는 저장 상태입니다(LC-01 `stage`). */
export type CleanupStage = 'INACTIVE' | 'STOPPED' | 'DISPOSED'

export type AppType = 'STATIC_WEBSITE' | 'FE_ONLY' | 'FE_BE' | 'FE_BE_DB'

export type Env = 'DEV' | 'PROD'

/** `ARCHIVE`는 정리 2단계 전의 지난 기록에만 있습니다. `RESTORE`는 비활성 앱의 백업 복구(LC-04)입니다. */
export type Operation = 'STOP' | 'RESTART' | 'ARCHIVE' | 'RESTORE' | 'DISPOSE'

/** 정리 기록 종류(기능 명세서 0.3). `*_STARTED` 뒤에 결과가 없으면 진행 중입니다. `ARCHIVE_*`는 지난 기록만 있습니다. `PURGED`는 최종 정리입니다. */
export type LifecycleEventType =
  | 'OWNER_NOTIFIED'
  | 'ADMIN_NOTIFIED'
  | 'EXTENDED'
  | 'OWNER_CHANGED'
  | 'STOP_STARTED'
  | 'STOPPED'
  | 'STOP_FAILED'
  | 'RESTART_STARTED'
  | 'RESTARTED'
  | 'RESTART_FAILED'
  | 'ARCHIVE_STARTED'
  | 'ARCHIVED'
  | 'ARCHIVE_FAILED'
  | 'RESTORE_STARTED'
  | 'RESTORED'
  | 'RESTORE_FAILED'
  | 'DISPOSE_NOTIFIED'
  | 'DISPOSE_STARTED'
  | 'DISPOSED'
  | 'DISPOSE_FAILED'
  | 'PURGED'
  | 'BACKUP_DELETED'
  | 'EXECUTION_RESUMED'
  | 'EXECUTION_STOPPED'

/** 실패 단계(API 명세서 `failedStep`, 기능 명세서 9.3.6~9.3.12). `STOP_SERVING`·`RESUME_SERVING`·`DELETE_RESOURCES`·`REDEPLOY`·`TAG_BACKUP`은 지난 기록에만 있습니다. */
export type FailedStep =
  | 'CANCEL_REVIEW'
  | 'QUIESCE'
  | 'PRECHECK'
  | 'STOP_SERVING'
  | 'BACKUP'
  | 'CONFIRM_TARGET'
  | 'CHECK_PROMOTION'
  | 'RESUME_EXECUTION'
  | 'STARTUP_TIMEOUT'
  | 'RESUME_SERVING'
  | 'DELETE_RESOURCES'
  | 'REDEPLOY'
  | 'DELETE_DATA'
  | 'RESTORE_DATA'
  | 'TAG_BACKUP'

export interface Actor {
  memberId: number
  name: string
}

export interface Owner {
  memberId: number
  name: string
  employeeNo: string | null
  /** 표시 이름에서 파싱한 부서. 이전 회원은 재로그인 전까지 null일 수 있습니다. */
  department: string | null
  retired: boolean
}

export interface CurrentOperation {
  operation: Operation
  status: 'IN_PROGRESS'
  startedAt: string
  /** 시스템(배치)이 시작했으면 null */
  actor: Actor | null
}

/** LC-01 정리 현황의 앱 한 건 */
export interface CleanupItem {
  projectId: number
  name: string
  type: AppType
  environments: Env[]
  owner: Owner
  /** 단계 진입일: 중단 예고 시작일(미접속 23일째) / 중단일 / 삭제일 (YYYY-MM-DD) */
  enteredOn: string | null
  /** 중단 예고일. 미접속이고 예고를 보낸 앱만 */
  notifiedOn: string | null
  /** 중단 예정일 / 삭제 예정일 / 이전 백업 만료일. 미접속인데 예고 전이면 null("알림 대기") */
  nextStageOn: string | null
  daysLeft: number | null
  currentOperation: CurrentOperation | null
  lastOperationFailed: boolean
  autoStopHalted: boolean
}

/** OPS-11 처리 이력의 기록 한 건 */
export interface LifecycleEvent {
  eventId: number
  type: LifecycleEventType
  /** 시스템이 남긴 기록이면 null */
  actor: Actor | null
  /** 사유·원인 등 사람이 읽는 설명 */
  detail: string | null
  /** 실패 단계(`*_FAILED`만) */
  failedStep: FailedStep | null
  /** 백업 S3 키(`DISPOSED`와 백업 뒤 실패한 `DISPOSE_FAILED`, 지난 기록은 `STOPPED`) */
  backupKey: string | null
  /** 중단 예정일(`OWNER_NOTIFIED`만) */
  respondUntil: string | null
  createdAt: string
}

/** OPS-06 등 비동기 작업의 202 응답 */
export interface OperationStarted {
  projectId: number
  operation: Operation
  status: 'IN_PROGRESS'
  eventId: number
  startedAt: string
}

export interface PageResult<T> {
  items: T[]
  page: number
  totalCount: number
}

interface PageBody<T> {
  data: T[]
  page: number
  totalCount: number
}

function toPageResult<T>(body: PageBody<T>): PageResult<T> {
  return { items: body.data, page: body.page, totalCount: body.totalCount }
}

/** LC-01 정리 현황. 남은 일수 적은 순(알림 전이면 뒤), 폐기는 최신순입니다. */
export async function getCleanupList(params: {
  stage: CleanupStage
  page: number
  size: number
}): Promise<PageResult<CleanupItem>> {
  const query = new URLSearchParams({
    stage: params.stage,
    page: String(params.page),
    size: String(params.size),
  })
  return toPageResult(
    await request<PageBody<CleanupItem>>(`/api/v1/admin/services/lifecycle?${query}`),
  )
}

/** OPS-11 처리 이력(최신순) */
export async function getLifecycleEvents(params: {
  projectId: number
  page: number
  size: number
}): Promise<PageResult<LifecycleEvent>> {
  const query = new URLSearchParams({ page: String(params.page), size: String(params.size) })
  return toPageResult(
    await request<PageBody<LifecycleEvent>>(
      `/api/v1/admin/services/${params.projectId}/events?${query}`,
    ),
  )
}

/** 비동기 작업을 시작합니다. 202는 "시작됨"이고, 진행·결과는 처리 이력으로 확인합니다. */
async function startOperation(path: string, payload?: object): Promise<OperationStarted> {
  const body = await request<{ data: OperationStarted }>(
    path,
    payload === undefined
      ? { method: 'POST' }
      : {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify(payload),
        },
  )
  return body.data
}

/** OPS-06 수동 중지 */
export function stopService(projectId: number, reason: string): Promise<OperationStarted> {
  return startOperation(`/api/v1/services/${projectId}/stop`, { reason })
}

/** OPS-07 재시작(`STOPPED` → 가동) */
export function restartService(projectId: number): Promise<OperationStarted> {
  return startOperation(`/api/v1/services/${projectId}/restart`)
}

/** 재시작하면 띄울 수 없는 환경 하나의 이유와 할 일(OPS-20) */
export interface RestartBlocker {
  env: Env
  reason: string
  action: string
}

/** OPS-20 재시작 전 점검. ready가 false면 복구 버튼을 막고 blockers를 보여 줍니다(S15P31A406-399). */
export interface RestartCheck {
  ready: boolean
  blockers: RestartBlocker[]
}

/** OPS-20 재시작 전 점검 조회. 관리자가 중단한 앱은 담당자가 고쳐 확인용 배포를 성공시켜야 ready입니다. */
export async function getRestartCheck(projectId: number): Promise<RestartCheck> {
  const body = await request<{ data: RestartCheck }>(
    `/api/v1/admin/services/${projectId}/restart-check`,
  )
  return body.data
}

/** OPS-21 실패한 release 정리 결과. 확인용 주소가 revertedFrom에서 revertedTo(마지막 정상 release)로 바뀌었습니다. */
export interface DevReleaseRevert {
  projectId: number
  revertedFrom: string
  revertedTo: string
}

/** OPS-21 실패한 release 정리. 바로 끝나는 요청(200)이고, 거절은 409 ERR-SVC-04입니다(fields에 배포 플랫폼 이유). */
export async function revertDevRelease(projectId: number): Promise<DevReleaseRevert> {
  const body = await request<{ data: DevReleaseRevert }>(
    `/api/v1/admin/services/${projectId}/dev-release/revert`,
    { method: 'POST' },
  )
  return body.data
}

/** LC-03 중단 앱 영구 삭제. 확인 창에서 사유를 받은 뒤 호출합니다. */
export async function deleteService(projectId: number, reason: string): Promise<OperationStarted> {
  const body = await request<{ data: OperationStarted }>(`/api/v1/admin/services/${projectId}`, {
    method: 'DELETE',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ reason }),
  })
  return body.data
}

/** LC-04 백업 복구(`DISPOSED` → `STOPPED`). 백업 삭제일 전날까지 할 수 있습니다. */
export function restoreService(projectId: number): Promise<OperationStarted> {
  return startOperation(`/api/v1/admin/services/${projectId}/restore`)
}

/** LC-02 사용 기간 연장의 200 응답 */
export interface Extended {
  projectId: number
  /** 새 사용 기한(지금 + 90일) */
  expiresAt: string
}

/** LC-02 사용 기간 연장. 비동기 작업이 아니라 바로 끝납니다(200). 관리자는 가동 중인 모든 앱을 연장할 수 있습니다. */
export async function extendService(projectId: number): Promise<Extended> {
  const body = await request<{ data: Extended }>(`/api/v1/services/${projectId}/extend`, {
    method: 'POST',
  })
  return body.data
}
