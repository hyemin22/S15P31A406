// 공개 배포 요청(DEP-02 요청, DEP-14 상세, DEP-05 취소) API. 백엔드가 구현되어 있어 바로 호출합니다.

import type { ApprovalStatus } from './approval'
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
 * isNew는 같은 앱의 직전 승인에서 승인되지 않았던(처음 공개면 모두) 데이터 소스, excluded는 승인자가 승인하며 제외한 데이터 소스입니다.
 */
export interface RequestedDataSource extends PublishRequestDataSource {
  /** 테이블명 또는 버킷 */
  key: string | null
  permissions: DataSourcePermission[]
  isNew: boolean
  excluded: boolean
}

/** 공개 배포 요청 상세(DEP-14)이자 취소 결과(DEP-05). 상태 값은 승인 화면과 같습니다. */
export interface PublishRequestDetail {
  publishRequestId: number
  projectId: number
  projectName: string
  status: ApprovalStatus
  /** 심사할 이미지(개발 환경에서 확인한 버전) */
  imageName: string
  changeLog: string
  dataSources: RequestedDataSource[]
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
}

/** DEP-02 본문. 공개 범위와 인증 설정은 받지 않습니다(로그인한 사내 사용자 모두). */
export interface ReleaseRequestBody {
  /** 개발 환경에서 확인한 버전. 프로젝트 상세의 developImageName을 그대로 보냅니다. */
  imageName: string
  changeLog: string
  /** 공개 후 쓸 데이터 소스. 데이터 소스 목록(DS-01)에 있는 것이면 앱에 등록하지 않은 것도 고를 수 있습니다. */
  dataSourceIds: number[]
}

/** DEP-02 응답. 요청은 승인 대기(PENDING)로 시작합니다. */
export interface ReleaseRequested {
  publishRequestId: number
  projectId: number
  status: ApprovalStatus
  imageName: string
  dataSourceIds: number[]
  requestedAt: string
}

/** DEP-02 공개 배포 요청. 업데이트도 항상 승인을 거칩니다. */
export function requestRelease(
  projectId: number,
  body: ReleaseRequestBody,
): Promise<ReleaseRequested> {
  return post<ReleaseRequested>(`/projects/${projectId}/deployments/release`, body)
}

/** DEP-14 공개 배포 요청 상세 */
export function getPublishRequest(publishRequestId: number): Promise<PublishRequestDetail> {
  return get<PublishRequestDetail>(`/publish-requests/${publishRequestId}`)
}

/** DEP-05 승인 전인 공개 배포 요청 취소. 요청자만 할 수 있고 사유는 받지 않습니다. */
export function cancelPublishRequest(publishRequestId: number): Promise<PublishRequestDetail> {
  return post<PublishRequestDetail>(`/publish-requests/${publishRequestId}/cancel`)
}

/** 이미지 이름에서 버전(태그)을 꺼냅니다. 태그가 없으면 이미지 이름 그대로 돌려줍니다. */
export function imageVersion(imageName: string): string {
  const tagStart = imageName.lastIndexOf(':')
  return tagStart > imageName.lastIndexOf('/') ? imageName.slice(tagStart + 1) : imageName
}
