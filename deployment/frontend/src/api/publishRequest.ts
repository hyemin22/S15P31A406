// 공개 배포 요청(DEP-02 요청, DEP-14 상세, DEP-05 취소) API. 백엔드가 구현되어 있어 바로 호출합니다.

import type { AccessScope, AccessScopeRequest } from './accessScope'
import type { ApprovalStatus, PromotionStep } from './approval'
import type { DataSourcePermission, DataSourceTarget } from './dataSource'
import { get, post } from './http'

export interface PublishRequestMember {
  memberId: number
  name: string
}

export interface PublishRequestDataSource {
  dataSourceId: number
  displayName: string
  target: DataSourceTarget
}

/**
 * 공개 요청에서 쓰겠다고 요청한 데이터 소스(DEP-14, APR-02). 승인자는 매번 요청된 데이터 소스 전부와 권한을 심사합니다.
 * isNew는 같은 앱의 직전 승인 요청에 없던(처음 공개면 모두) 데이터 소스입니다.
 */
export interface RequestedDataSource extends PublishRequestDataSource {
  /** 테이블명 또는 버킷 */
  key: string | null
  permissions: DataSourcePermission[]
  isNew: boolean
}

/** 기획서 보안 검사(거버넌스 RAG) 판정. FAIL이어도 공개 요청은 접수되고 승인자가 판단합니다. */
export type RagStatus = 'PASS' | 'FAIL'

/** 기능 하나의 판정. citations는 근거 문서(`문서 제목 - 섹션 (출처)`)입니다. */
export interface RagFeature {
  name: string
  verdict: RagStatus
  description: string
  suggestion: string | null
  citations: string[]
}

/** 기획서 보안 검사 결과 전체(APR-02) */
export interface RagResult {
  status: RagStatus
  checkedAt: string
  /** PLAN.md를 읽은 커밋 */
  commitSha: string
  features: RagFeature[]
}

/** 요청자에게 주는 기획서 보안 검사 요약(DEP-02·DEP-14). failedFeatures는 승인자가 함께 볼 항목입니다. */
export interface RagResultSummary {
  status: RagStatus
  failedFeatures: RagFeature[]
}

/** 공개 배포 요청 상세(DEP-14)이자 취소 결과(DEP-05). 상태 값은 승인 화면과 같습니다. */
export interface PublishRequestDetail {
  publishRequestId: number
  projectId: number
  projectName: string
  status: ApprovalStatus
  /** 심사할 이미지(개발 환경에서 확인한 버전) */
  imageName: string
  /** 직전 승인(지금 공개된 버전)과 같은 버전의 요청이면 true. 코드는 그대로이고 공개 범위·사용 데이터만 바꿉니다(S15P31A406-423). */
  sameVersion?: boolean
  changeLog: string
  dataSources: RequestedDataSource[]
  /** 운영 주소를 열 수 있는 대상. 공개 범위를 받기 전의 지난 요청은 사내 전체입니다. */
  accessScope?: AccessScope | null
  requester: PublishRequestMember
  /** 판정 전이거나 취소된 요청이면 null */
  reviewer: PublishRequestMember | null
  reviewerComment: string | null
  requestedAt: string
  /** 판정하거나 취소하기 전이면 null */
  closedAt: string | null
  /** 승인되면 공개될 주소 */
  serviceUrl: string
  /** 심사 중인 개발 pod의 확인용 주소 */
  devServiceUrl: string
  /** 앱 DB 공개 승인 전환의 단계. 앱 DB가 없는 앱은 null */
  promotionStep?: PromotionStep | null
  /** 전환 실패 사유(마이그레이션 로그 끝부분, 비밀값 가림) */
  promotionError?: string | null
  /** 기획서 보안 검사 요약. 꺼져 있었거나 이 기능 전의 요청은 null */
  ragResult?: RagResultSummary | null
}

/** DEP-02 본문. 공개 범위는 요청마다 새로 고르고, 인증 설정은 받지 않습니다(회사 계정 로그인). */
export interface ReleaseRequestBody {
  /** 개발 환경에서 확인한 버전. 프로젝트 상세의 developImageName을 그대로 보냅니다. */
  imageName: string
  changeLog: string
  /** 공개 후 쓸 데이터 소스. 데이터 소스 목록(DS-01)에 있는 것이면 앱에 등록하지 않은 것도 고를 수 있습니다. */
  dataSourceIds: number[]
  /** 운영 주소를 열 수 있는 대상. 사내 전체·부서·사용자 중 하나 이상을 골라야 합니다. */
  accessScope: AccessScopeRequest
}

/** DEP-02 응답. 요청은 승인 대기(PENDING)로 시작합니다. */
export interface ReleaseRequested {
  publishRequestId: number
  projectId: number
  status: ApprovalStatus
  imageName: string
  dataSourceIds: number[]
  accessScope?: AccessScope | null
  requestedAt: string
  /** 기획서 보안 검사 요약. FAIL이어도 요청은 접수되었습니다. 꺼져 있으면 null */
  ragResult?: RagResultSummary | null
}

/** DEP-02 공개 배포 요청. 업데이트도 항상 승인을 거칩니다. */
export function requestRelease(
  projectId: number,
  body: ReleaseRequestBody,
): Promise<ReleaseRequested> {
  return post<ReleaseRequested>(`/projects/${projectId}/deployments/release`, body)
}

/** 공개 요청의 변경 커밋 하나(DEP-15). 커밋 메시지는 저장소 사용자가 쓴 글이라 보여 주기만 합니다. */
export interface ReleaseCommit {
  sha: string
  shortSha: string
  title: string
  authorName: string
  committedAt: string
}

/** DEP-15 응답. 이전 공개 버전(처음 공개면 템플릿 Fork) 이후 확인용 버전까지의 커밋을 최근 것부터 담습니다. 머지 커밋은 뺍니다. */
export interface ReleaseCommits {
  projectId: number
  /** 이번에 공개할 버전(developImageName) */
  imageName: string
  /** 지금 공개된 버전. 처음 공개면 null */
  previousImageName: string | null
  firstRelease: boolean
  commits: ReleaseCommit[]
  /** 커밋이 많아 최근 것만 담았으면 true */
  truncated: boolean
}

/** DEP-15 공개 요청 변경 커밋. 변경 내역의 기본값을 채울 때 씁니다. */
export function listReleaseCommits(projectId: number): Promise<ReleaseCommits> {
  return get<ReleaseCommits>(`/projects/${projectId}/deployments/release/commits`)
}

/** 커밋 제목을 글머리표(`- 제목`)로 잇습니다. [maxLength]를 넘으면 넘기 전 줄까지만 담고 truncated로 알립니다. */
export function commitBullets(
  commits: Pick<ReleaseCommit, 'title'>[],
  maxLength: number,
): { text: string; truncated: boolean } {
  let text = ''
  for (const commit of commits) {
    const line = `- ${commit.title.trim()}`
    const next = text === '' ? line : `${text}\n${line}`
    if (next.length > maxLength) {
      // 첫 줄부터 넘치면 그 줄을 잘라서라도 담습니다.
      return { text: text === '' ? line.slice(0, maxLength) : text, truncated: true }
    }
    text = next
  }
  return { text, truncated: false }
}

/** DEP-14 공개 배포 요청 상세 */
export function getPublishRequest(publishRequestId: number): Promise<PublishRequestDetail> {
  return get<PublishRequestDetail>(`/publish-requests/${publishRequestId}`)
}

/** DEP-05 승인 전인 공개 배포 요청 취소. 요청자만 할 수 있고 사유는 받지 않습니다. */
export function cancelPublishRequest(publishRequestId: number): Promise<PublishRequestDetail> {
  return post<PublishRequestDetail>(`/publish-requests/${publishRequestId}/cancel`)
}

/** digest로 가리킨 이미지는 앞 12자리만 보여 줍니다. 64자 전체는 화면을 넘치고, 12자리면 구분하기에 충분합니다. */
const DIGEST_DISPLAY_LENGTH = 12

/**
 * 이미지 이름에서 버전을 꺼냅니다. 파이프라인이 올린 이미지는 `<저장소>@sha256:<digest>`이므로 `sha256:<앞 12자리>`를,
 * 태그로 가리키면 태그를, 둘 다 없으면 이미지 이름 그대로 돌려줍니다.
 */
export function imageVersion(imageName: string): string {
  const digestStart = imageName.indexOf('@sha256:')
  if (digestStart >= 0) {
    const digest = imageName.slice(digestStart + '@sha256:'.length)
    return `sha256:${digest.slice(0, DIGEST_DISPLAY_LENGTH)}`
  }
  const tagStart = imageName.lastIndexOf(':')
  return tagStart > imageName.lastIndexOf('/') ? imageName.slice(tagStart + 1) : imageName
}
