// 공개 버전 목록(DEP-12)과 롤백(DEP-13) API(S15P31A406-56 · 351).
// 운영 중인 앱의 공개 주소를 이전에 승인된 버전으로 되돌립니다. 담당 현업자와 관리자가 합니다.
// 앱 DB를 쓰는 앱은 그 버전이 쓰던 공개 DB 백업으로 함께 되돌리므로, 그 버전이 교체된 뒤 들어온 데이터가 사라집니다(ADR 0035 6절).
// 롤백은 끝까지 기다리지 않고(202) 진행 상황은 버전 목록의 rollback으로 다시 읽습니다.

import { get, post } from './http'

export type RollbackStatus = 'IN_PROGRESS' | 'SUCCEEDED' | 'FAILED'

/** RESERVE_SPACE · LOCK_WRITES · RESTORE · UNLOCK_WRITES는 앱 DB를 쓰는 앱만 거칩니다. */
export type RollbackStep =
  'RESERVE_SPACE' | 'LOCK_WRITES' | 'RESTORE' | 'DEPLOY' | 'SWITCH_ROUTE' | 'UNLOCK_WRITES'

export interface Rollback {
  rollbackId: number
  publishRequestId: number
  imageName: string
  fromImageName: string
  restoresDatabase: boolean
  status: RollbackStatus
  step: RollbackStep
  error: string | null
  requestedAt: string
  finishedAt: string | null
}

/** 되돌릴 수 있는지 본 승인 버전 하나. backupCreatedAt은 그 버전이 교체되며 공개 DB를 백업한 일시입니다. */
export interface RollbackVersion {
  publishRequestId: number
  imageName: string
  changeLog: string
  approvedAt: string
  available: boolean
  unavailableReason: string | null
  backupCreatedAt: string | null
  backupExpiresAt: string | null
}

/** DEP-12 응답. blockedReason이 있으면 지금은 어느 버전으로도 되돌릴 수 없습니다. */
export interface RollbackVersions {
  projectId: number
  currentImageName: string | null
  appDatabase: boolean
  blockedReason: string | null
  versions: RollbackVersion[]
  rollback: Rollback | null
}

export function getRollbackVersions(projectId: number): Promise<RollbackVersions> {
  return get<RollbackVersions>(`/projects/${projectId}/versions`)
}

/**
 * DEP-13. confirmDataLoss는 확인 창의 「데이터가 사라짐」 확인입니다.
 * 앱 DB를 쓰는 앱은 서버도 true를 요구하고(아니면 400), 다른 앱은 보지 않습니다.
 */
export function requestRollback(
  projectId: number,
  targetVersion: number,
  confirmDataLoss: boolean,
): Promise<Rollback> {
  return post<Rollback>(`/projects/${projectId}/rollback`, { targetVersion, confirmDataLoss })
}
