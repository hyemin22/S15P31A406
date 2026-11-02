// 데이터 소스 목록(DS-01)·상세(DS-05) API. 로그인한 누구나 부를 수 있습니다.
// 등록·수정·삭제(DS-02~04)를 하는 관리 화면은 운영 관리로 옮겼습니다(S15P31A406-306).

import { get } from './http'

export type DataSourceTarget = 'ATHENA_TABLE' | 'SHARED_RDBMS' | 'OBJECT_STORAGE'

export type DataSourcePermission = 'CREATE' | 'READ' | 'UPDATE' | 'DELETE' | 'PRIVATE_APP_TABLE'

/** 관리자가 적은 데이터 모양 원문의 형식(S15P31A406-426) */
export type DataSchemaFormat = 'JSON_SCHEMA' | 'XSD' | 'AVRO' | 'OTHER'

/** 화면에 보일 데이터 모양 형식 이름 */
export const DATA_SCHEMA_FORMAT_LABELS: Record<DataSchemaFormat, string> = {
  JSON_SCHEMA: 'JSON Schema',
  XSD: 'XSD',
  AVRO: 'Avro',
  OTHER: '기타',
}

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

/** 쓰기 권한. 데이터 소스에 하나라도 있으면 공개 요청·승인 화면에서 강조합니다. */
export const WRITE_PERMISSIONS: readonly DataSourcePermission[] = ['CREATE', 'UPDATE', 'DELETE']

export function hasWritePermission(permissions: readonly DataSourcePermission[]): boolean {
  return permissions.some((permission) => WRITE_PERMISSIONS.includes(permission))
}

export interface DataSource {
  dataSourceId: number
  target: DataSourceTarget
  /** 테이블명 또는 버킷·경로. 앱 전용 DB만 주는 공용 PostgreSQL은 null일 수 있습니다. */
  key: string | null
  /** 오브젝트 스토리지의 버킷. 다른 종류는 null입니다. */
  bucket: string | null
  /** 오브젝트 스토리지의 버킷 안 경로. 버킷 전체면 null, /로 끝나면 폴더입니다. */
  path: string | null
  /** 세부 권한. 하나 이상이고 위 선택지 순서로 정렬되어 있습니다. */
  permissions: DataSourcePermission[]
  displayName: string
  description: string | null
  /** 데이터 모양 원문의 형식. 원문이 없으면 null입니다. 원문은 상세(DS-05)로 봅니다. */
  dataSchemaFormat: DataSchemaFormat | null
}

/** DS-05 상세. 목록 항목에 데이터 모양 원문을 더합니다. */
export interface DataSourceDetail extends DataSource {
  dataSchema: string | null
}

/** DS-01 데이터 소스 목록(종류, 표시명 순). 공개 요청의 선택 목록입니다. */
export function listDataSources(): Promise<DataSource[]> {
  return get<DataSource[]>('/data-sources')
}

/** DS-05 데이터 소스 상세(데이터 모양 원문 포함). 공개 요청의 스키마 보기를 펼칠 때 부릅니다. */
export function getDataSource(dataSourceId: number): Promise<DataSourceDetail> {
  return get<DataSourceDetail>(`/data-sources/${dataSourceId}`)
}
