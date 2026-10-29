// 데이터 소스(ADM-04) API. DS-01 목록, DS-02 등록, DS-03 수정, DS-04 삭제(docs/wiki/02-architecture/api-spec.md).
// 배포 플랫폼 백엔드의 API지만 운영 관리 주소의 같은 경로를 Gateway가 배포 플랫폼 백엔드로 보내므로 상대 경로로 부릅니다
// (S15P31A406-306, docs/conventions/api.md §1). 등록·수정·삭제는 관리자만 부를 수 있습니다(아니면 403).
import { request, requestNoContent } from '@/api/client'

export type DataSourceTarget = 'ATHENA_TABLE' | 'SHARED_RDBMS' | 'OBJECT_STORAGE'

export type DataSourcePermission = 'CREATE' | 'READ' | 'UPDATE' | 'DELETE' | 'PRIVATE_APP_TABLE'

/** 화면에 보일 종류 이름. 선택지 순서도 이 순서입니다. */
export const DATA_SOURCE_TARGET_LABELS: Record<DataSourceTarget, string> = {
  ATHENA_TABLE: 'Athena 테이블',
  SHARED_RDBMS: '공용 PostgreSQL',
  OBJECT_STORAGE: '오브젝트 스토리지',
}

/** 화면에 보일 세부 권한 이름. 선택지 순서도 이 순서입니다(서버의 정렬 순서와 같음). */
export const DATA_SOURCE_PERMISSION_LABELS: Record<DataSourcePermission, string> = {
  CREATE: '생성',
  READ: '읽기',
  UPDATE: '수정',
  DELETE: '삭제',
  PRIVATE_APP_TABLE: '앱 전용 DB',
}

/**
 * 테이블명·버킷이 있어야 하는지 봅니다(서버의 DataSource.isKeyRequired와 같은 규칙).
 * 공용 PostgreSQL에서 앱 전용 DB 권한만 주면 DB는 플랫폼이 앱마다 만들므로 비워 둘 수 있습니다.
 */
export function isDataSourceKeyRequired(
  target: DataSourceTarget,
  permissions: readonly DataSourcePermission[],
): boolean {
  return !(
    target === 'SHARED_RDBMS' &&
    permissions.length > 0 &&
    permissions.every((permission) => permission === 'PRIVATE_APP_TABLE')
  )
}

export interface DataSource {
  dataSourceId: number
  target: DataSourceTarget
  /** 테이블명 또는 버킷. 앱 전용 DB만 주는 공용 PostgreSQL은 null일 수 있습니다. */
  key: string | null
  /** 세부 권한. 하나 이상이고 위 선택지 순서로 정렬되어 있습니다. */
  permissions: DataSourcePermission[]
  displayName: string
  description: string | null
}

/** 등록·수정 본문. 수정도 모든 값을 다시 보냅니다. */
export interface DataSourceBody {
  target: DataSourceTarget
  /** 비워 둘 수 있으면(isDataSourceKeyRequired가 false) null을 보냅니다. */
  key: string | null
  permissions: DataSourcePermission[]
  displayName: string
  description: string | null
}

/** DS-01 데이터 소스 목록(종류, 표시명 순) */
export async function getDataSources(): Promise<DataSource[]> {
  return (await request<{ data: DataSource[] }>('/api/v1/data-sources')).data
}

/**
 * DS-02 데이터 소스 등록. 같은 종류에 같은 테이블명·버킷이 있으면 ERR-DS-02(409),
 * 테이블명 없는 앱 전용 DB가 이미 있으면 ERR-DS-04(409)입니다. 수정(DS-03)도 같습니다.
 */
export async function createDataSource(body: DataSourceBody): Promise<DataSource> {
  return (
    await request<{ data: DataSource }>('/api/v1/admin/data-sources', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    })
  ).data
}

/** DS-03 데이터 소스 수정 */
export async function updateDataSource(
  dataSourceId: number,
  body: DataSourceBody,
): Promise<DataSource> {
  return (
    await request<{ data: DataSource }>(`/api/v1/admin/data-sources/${dataSourceId}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    })
  ).data
}

/** DS-04 데이터 소스 삭제. 앱이나 공개 요청에서 쓰고 있으면 ERR-DS-03(409)입니다. */
export function deleteDataSource(dataSourceId: number): Promise<void> {
  return requestNoContent(`/api/v1/admin/data-sources/${dataSourceId}`, { method: 'DELETE' })
}
