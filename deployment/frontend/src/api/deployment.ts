// 개발 배포(DEP-01 요청) API. 백엔드가 구현되어 있어 바로 호출합니다.

import { post } from './http'

export type PipelineStatus = 'QUEUED' | 'IN_PROGRESS' | 'SUCCEEDED' | 'FAILED' | 'CANCELED'

/** DEP-01 응답. deploymentId는 Jenkins 실행 하나를 가리키고, 진행 상황은 DEP-06으로 봅니다. */
export interface DeploymentStarted {
  deploymentId: string
  status: PipelineStatus
}

/** DEP-01 개발 배포 요청. gitRef는 브랜치 이름이나 커밋 SHA입니다. */
export function requestDevDeploy(projectId: number, gitRef: string): Promise<DeploymentStarted> {
  return post<DeploymentStarted>(`/projects/${projectId}/deployments/dev`, { gitRef })
}
