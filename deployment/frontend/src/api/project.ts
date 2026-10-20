// 프로젝트(PROJ-02 상세)와 저장소(REPO-04 브랜치 목록) API. 백엔드가 구현되어 있어 바로 호출합니다.

import type { PublishRequestDataSource } from './publishRequest'
import { get } from './http'

export type AppStatus = 'DEVELOPING' | 'OPERATING' | 'STOPPED' | 'ARCHIVED' | 'DISPOSED'

/** 프로젝트에 등록한 데이터 소스. 운영 데이터 접근 권한을 받기 전이면 grantedAt이 null입니다. */
export interface ProjectDataSource extends PublishRequestDataSource {
  grantedAt: string | null
}

/** PROJ-02 프로젝트 상세 중 배포 요청 화면이 쓰는 값 */
export interface ProjectDetail {
  projectId: number
  name: string
  status: AppStatus
  owner: { memberId: number; name: string }
  dataSources: ProjectDataSource[]
  /** 연결한 GitLab 저장소. 연결하지 않았으면 null */
  repoUrl: string | null
  serviceUrl: string
  devServiceUrl: string
  /** 지금 운영 중인 이미지. 공개한 적이 없으면 null */
  deployImageName: string | null
  /** 지금 개발 환경에 떠 있는 이미지. 공개 배포 요청은 이 값을 그대로 보냅니다. */
  developImageName: string | null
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

/** PROJ-02 프로젝트 상세 */
export function getProject(projectId: number): Promise<ProjectDetail> {
  return get<ProjectDetail>(`/projects/${projectId}`)
}

/** REPO-04 브랜치 목록. 기본 브랜치가 맨 앞, 나머지는 최근 커밋 순입니다. */
export function listBranches(projectId: number): Promise<Branch[]> {
  return get<Branch[]>(`/projects/${projectId}/repository/branches`)
}
