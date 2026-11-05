// 현업자가 보는 보안 검사(Trivy) 결과 API(DEP-17 확인용 배포, DEP-18 공개 요청). 백엔드가 구현되어 있어 바로 호출합니다.
// 결과 모양(TrivyResult)은 승인자가 보는 APR-02와 같고, Jenkins 빌드 주소(buildUrl)는 늘 null입니다.

import type { ApprovalStatus, TrivyResult } from './approval'
import { get } from './http'

/**
 * 결과를 볼 수 있는지. RUNNING: 검사 중, DONE: result 있음(status가 ERROR면 검사하지 못함),
 * NOT_RUN: 검사하지 않음(확인용 배포는 보안 검사 단계 전에 멈춤, 공개 요청은 결과 없이 끝남),
 * UNAVAILABLE: 보안 검사 단계는 실행됐지만 빌드 로그에서 결과를 찾지 못함(확인용 배포만).
 */
export type SecurityScanState = 'RUNNING' | 'DONE' | 'NOT_RUN' | 'UNAVAILABLE'

/** DEP-17 확인용 배포의 보안 검사 결과. 빌드 로그에 남은 결과를 읽습니다. */
export interface DevSecurityScan {
  deploymentId: string
  /** Jenkins 빌드 번호. 앱 빌드를 시작하기 전이면 null입니다. */
  buildNumber: number | null
  state: SecurityScanState
  /** state가 DONE일 때만 있습니다. */
  result: TrivyResult | null
}

/** DEP-18 공개 요청의 보안 검사 결과. 공개 요청 때 다시 돌려 남긴 결과이고 승인자가 보는 것과 같습니다. */
export interface PublishSecurityScan {
  publishRequestId: number
  projectId: number
  /** 공개 요청의 상태. 심사 중(PENDING)일 때만 결과를 기다립니다. */
  requestStatus: ApprovalStatus
  state: SecurityScanState
  /** state가 DONE일 때만 있습니다. */
  result: TrivyResult | null
}

/** DEP-17. 담당 현업자와 관리자만 볼 수 있고, 빌드 기록이 없으면 ERR-DEP-01(404)입니다. */
export function getDevSecurityScan(deploymentId: string): Promise<DevSecurityScan> {
  return get<DevSecurityScan>(`/deployments/${encodeURIComponent(deploymentId)}/security-scan`)
}

/** DEP-18. 요청자, 앱 담당 현업자, 승인자, 관리자만 볼 수 있습니다(그 밖은 ERR-COMMON-03). */
export function getPublishSecurityScan(publishRequestId: number): Promise<PublishSecurityScan> {
  return get<PublishSecurityScan>(`/publish-requests/${publishRequestId}/security-scan`)
}
