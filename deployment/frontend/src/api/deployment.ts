// 개발 배포(DEP-01 요청, DEP-10 빌드 로그, DEP-16 취소) API. 백엔드가 구현되어 있어 바로 호출합니다.

import { get, post } from './http'

export type PipelineStatus = 'QUEUED' | 'IN_PROGRESS' | 'SUCCEEDED' | 'FAILED' | 'CANCELED'

/**
 * 앱의 최근 확인용 배포 상태(PROJ-02·PROJ-08의 latestDevDeployment). 서버가 DB에 기록한 값입니다.
 * 빌드 중(BUILDING) → 빌드가 실패하면 FAILED, 성공하면 확인용 주소에 반영 중(DEPLOYING) → 반영을 마치면 SUCCEEDED(못 하면 FAILED).
 * 빌드 중에 취소하면 CANCELED입니다.
 */
export type DevDeployStatus = 'BUILDING' | 'DEPLOYING' | 'SUCCEEDED' | 'FAILED' | 'CANCELED'

/** 아직 끝나지 않은 상태. 화면은 이 상태인 동안 앱을 다시 읽어 옵니다. */
export function isDevDeployInProgress(status: DevDeployStatus | null | undefined): boolean {
  return status === 'BUILDING' || status === 'DEPLOYING'
}

/** PROJ-02·PROJ-08의 최근 확인용 배포. 이 기능이 생긴 뒤 확인용 배포를 요청한 적이 없으면 null입니다. */
export interface LatestDevDeployment {
  deploymentId: string
  status: DevDeployStatus
}

/** DEP-01 응답. deploymentId는 Jenkins 실행 하나를 가리키고, 진행 상황은 DEP-06으로 봅니다. */
export interface DeploymentStarted {
  deploymentId: string
  status: PipelineStatus
}

/** DEP-10 빌드 로그. 로그가 길면 뒷부분만 담고 truncated가 true입니다. */
export interface BuildLog {
  deploymentId: string
  /** Jenkins 빌드 번호. 앱 빌드를 시작하기 전에 끝났으면 null입니다. */
  buildNumber: number | null
  log: string
  truncated: boolean
}

/** DEP-16 취소 결과. 빌드를 멈췄으면 CANCELED, 이미 끝난 빌드면 실제 결과입니다. */
export interface DeploymentCanceled {
  deploymentId: string
  status: DevDeployStatus
}

/**
 * DEP-01 개발 배포 요청. gitRef는 브랜치 이름이나 커밋 SHA입니다.
 * appDatabase는 앱 전용 DB(테스트 DB)를 켜거나(true) 끕니다(false). 지금 설정 그대로면 보내지 않습니다(undefined).
 * 공간이 모자라면 ERR-ADB-01, 백엔드 없는 앱은 ERR-ADB-03, 공개 DB가 있는데 끄면 ERR-ADB-04(모두 409)입니다.
 */
export function requestDevDeploy(
  projectId: number,
  gitRef: string,
  appDatabase?: boolean,
): Promise<DeploymentStarted> {
  return post<DeploymentStarted>(`/projects/${projectId}/deployments/dev`, {
    gitRef,
    ...(appDatabase === undefined ? {} : { appDatabase }),
  })
}

/** DEP-10 빌드 로그. 담당 현업자와 관리자만 볼 수 있고, 빌드 기록이 없으면 ERR-DEP-01(404)입니다. */
export function getBuildLog(deploymentId: string): Promise<BuildLog> {
  return get<BuildLog>(`/deployments/${encodeURIComponent(deploymentId)}/logs`)
}

/**
 * DEP-16 확인용 배포 취소. 담당 현업자와 관리자가 빌드 중인 배포를 멈춥니다.
 * 이미 확인용 주소에 반영 중이면 ERR-DEP-12(409)입니다.
 */
export function cancelDevDeploy(deploymentId: string): Promise<DeploymentCanceled> {
  return post<DeploymentCanceled>(`/deployments/${encodeURIComponent(deploymentId)}/cancel`)
}
