// 데이터 소스(DS-01 목록, DS-02 등록, DS-03 수정, DS-04 삭제) API. 백엔드가 구현되어 있어 바로 호출합니다.
// 목록은 로그인한 누구나, 등록·수정·삭제는 관리자만 부를 수 있습니다(아니면 403).

import { del, get, post, put } from './http'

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
  PRIVATE_APP_TABLE: '앱 전용 테이블',
}

/** 쓰기 권한. 데이터 소스에 하나라도 있으면 공개 요청·승인 화면에서 강조합니다. */
export const WRITE_PERMISSIONS: readonly DataSourcePermission[] = ['CREATE', 'UPDATE', 'DELETE']

export function hasWritePermission(permissions: readonly DataSourcePermission[]): boolean {
  return permissions.some((permission) => WRITE_PERMISSIONS.includes(permission))
}

/**
 * 테이블명·버킷이 있어야 하는지 봅니다(서버의 DataSource.isKeyRequired와 같은 규칙).
 * 공용 PostgreSQL에서 앱 전용 테이블 권한만 주면 테이블은 앱이 만들므로 비워 둘 수 있습니다.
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
  /** 테이블명 또는 버킷. 앱 전용 테이블만 주는 공용 PostgreSQL은 null일 수 있습니다. */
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

/** DS-01 데이터 소스 목록(종류, 표시명 순). 프로젝트 등록·공개 요청의 선택 목록입니다. */
export function listDataSources(): Promise<DataSource[]> {
  return get<DataSource[]>('/data-sources')
}

/**
 * DS-02 데이터 소스 등록. 같은 종류에 같은 테이블명·버킷이 있으면 ERR-DS-02(409),
 * 테이블명 없는 앱 전용 테이블이 이미 있으면 ERR-DS-04(409)입니다. 수정(DS-03)도 같습니다.
 */
export function createDataSource(body: DataSourceBody): Promise<DataSource> {
  return post<DataSource>('/admin/data-sources', body)
}

/** DS-03 데이터 소스 수정 */
export function updateDataSource(dataSourceId: number, body: DataSourceBody): Promise<DataSource> {
  return put<DataSource>(`/admin/data-sources/${dataSourceId}`, body)
}

/** DS-04 데이터 소스 삭제. 앱이나 공개 요청에서 쓰고 있으면 ERR-DS-03(409)입니다. */
export function deleteDataSource(dataSourceId: number): Promise<void> {
  return del(`/admin/data-sources/${dataSourceId}`)
}
