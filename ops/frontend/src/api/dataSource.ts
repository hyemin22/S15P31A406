// 데이터 소스(ADM-04) API. DS-01 목록, DS-05 상세, DS-02 등록, DS-03 수정, DS-04 삭제(docs/wiki/02-architecture/api-spec.md).
// 배포 플랫폼 백엔드의 API지만 운영 관리 주소의 같은 경로를 Gateway가 배포 플랫폼 백엔드로 보내므로 상대 경로로 부릅니다
// (S15P31A406-306, docs/conventions/api.md §1). 등록·수정·삭제는 관리자만 부를 수 있습니다(아니면 403).
import { request, requestNoContent } from '@/api/client'

export type DataSourceTarget = 'ATHENA_TABLE' | 'SHARED_RDBMS' | 'OBJECT_STORAGE'

export type DataSourcePermission = 'CREATE' | 'READ' | 'UPDATE' | 'DELETE' | 'PRIVATE_APP_TABLE'

/** 데이터 모양 원문의 형식(S15P31A406-426) */
export type DataSchemaFormat = 'JSON_SCHEMA' | 'XSD' | 'AVRO' | 'OTHER'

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

/** 화면에 보일 데이터 모양 형식 이름. 선택지 순서도 이 순서입니다. */
export const DATA_SCHEMA_FORMAT_LABELS: Record<DataSchemaFormat, string> = {
  JSON_SCHEMA: 'JSON Schema',
  XSD: 'XSD',
  AVRO: 'Avro',
  OTHER: '기타',
}

/** 데이터 모양 원문 상한(UTF-8 1MB, 서버의 DataSchemas.MAX_BYTES와 같음) */
export const DATA_SCHEMA_MAX_BYTES = 1_048_576

const XSD_ROOT = /<\s*(xs|xsd):schema\b/
const XSD_NAMESPACE = /xmlns(:[\w.-]+)?\s*=\s*["']http:\/\/www\.w3\.org\/2001\/XMLSchema["']/

function parseJson(text: string): unknown {
  try {
    return JSON.parse(text) as unknown
  } catch {
    return undefined
  }
}

/**
 * 원문으로 형식을 정합니다(서버의 DataSchemas.detect와 같은 규칙). 관리자가 형식을 고르지 않았을 때 보여 줍니다.
 * JSON이고 `$schema`가 있으면 JSON Schema, XML Schema면 XSD, `type: record`와 `fields`가 있으면 Avro, 그 밖은 기타입니다.
 */
export function detectDataSchemaFormat(text: string): DataSchemaFormat {
  const trimmed = text.trim()
  if (trimmed.startsWith('<')) {
    return XSD_ROOT.test(trimmed) || XSD_NAMESPACE.test(trimmed) ? 'XSD' : 'OTHER'
  }
  const json = parseJson(trimmed)
  if (typeof json !== 'object' || json === null || Array.isArray(json)) return 'OTHER'
  const record = json as Record<string, unknown>
  if ('$schema' in record) return 'JSON_SCHEMA'
  if (record.type === 'record' && Array.isArray(record.fields)) return 'AVRO'
  return 'OTHER'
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

/** DS-05 상세. 목록 항목에 데이터 모양 원문을 더합니다. 등록·수정 결과도 이 모양입니다. */
export interface DataSourceDetail extends DataSource {
  dataSchema: string | null
}

/** 등록·수정 본문. 수정도 모든 값을 다시 보냅니다. */
export interface DataSourceBody {
  target: DataSourceTarget
  /** 비워 둘 수 있으면(isDataSourceKeyRequired가 false) null을 보냅니다. */
  key: string | null
  permissions: DataSourcePermission[]
  displayName: string
  description: string | null
  /** 데이터 모양 원문. 없으면 null입니다. */
  dataSchema: string | null
  /** 원문의 형식. 원문이 없으면 null을 보냅니다. null이면 서버가 원문으로 정합니다. */
  dataSchemaFormat: DataSchemaFormat | null
}

/** DS-01 데이터 소스 목록(종류, 표시명 순) */
export async function getDataSources(): Promise<DataSource[]> {
  return (await request<{ data: DataSource[] }>('/api/v1/data-sources')).data
}

/** DS-05 데이터 소스 상세(데이터 모양 원문 포함). 없으면 ERR-DS-01(404)입니다. */
export async function getDataSource(dataSourceId: number): Promise<DataSourceDetail> {
  return (await request<{ data: DataSourceDetail }>(`/api/v1/data-sources/${dataSourceId}`)).data
}

/**
 * DS-02 데이터 소스 등록. 같은 종류에 같은 테이블명·버킷이 있으면 ERR-DS-02(409),
 * 테이블명 없는 앱 전용 DB가 이미 있으면 ERR-DS-04(409)입니다. 수정(DS-03)도 같습니다.
 */
export async function createDataSource(body: DataSourceBody): Promise<DataSourceDetail> {
  return (
    await request<{ data: DataSourceDetail }>('/api/v1/admin/data-sources', {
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
): Promise<DataSourceDetail> {
  return (
    await request<{ data: DataSourceDetail }>(`/api/v1/admin/data-sources/${dataSourceId}`, {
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
