// 서비스 상세 「앱 DB」의 관리자 SQL 콘솔(SQL-02)과 공간 정리(ADB-03) API(ADR 0035 10·13절, S15P31A406-349).
// 배포 플랫폼 백엔드의 API지만 운영 관리 주소의 /api/v1/admin/projects를 Gateway가 배포 플랫폼 백엔드로 보내므로 상대 경로로 부릅니다
// (S15P31A406-306, docs/conventions/api.md §1). 상태 · 스키마 · 실행 기록(ADB-01 · 02, SQL-03)도 같은 경로 아래에 같은 응답으로 있습니다.
// 모두 관리자만 부르고, 서버가 그 환경의 관리 계정(모든 권한)으로 직접 로그인해 한 문장만 실행합니다.
// 공개 DB는 먼저 읽기 전용으로 실행해 쓰기 문장이면 ERR-ADB-03(409)으로 답하고, 화면이 앱 이름을 확인받은 뒤 confirmWrite로 다시 보냅니다.
import { request } from '@/api/client'

/** DEV는 확인용 앱의 테스트 DB, PROD는 공개 앱의 공개 DB입니다. */
export type AppDbEnv = 'DEV' | 'PROD'

/** 환경 하나의 앱 DB. DB 이름 · 주소 · 계정은 주지 않습니다. */
export interface AppDatabaseEnv {
  env: AppDbEnv
  exists: boolean
  /** 1분마다 잰 크기(바이트). 재기 전이면 null */
  sizeBytes: number | null
  sizeMeasuredAt: string | null
  createdAt: string | null
  /** 적용된 마지막 Flyway 버전. 마이그레이션이 없으면 null */
  migrationVersion: string | null
}

/** ADB-01 응답. databases는 늘 DEV · PROD 순서로 둘입니다. */
export interface AppDatabaseStatus {
  projectId: number
  /** 플랫폼 기능이 꺼졌거나 서버가 없는 앱이면 false */
  available: boolean
  sizeLimitBytes: number
  /** 공개 승인 전환 중. 그동안 공개 DB는 조회만 되고 정리하지 않습니다. */
  promoting: boolean
  databases: AppDatabaseEnv[]
}

export interface AppDatabaseColumn {
  name: string
  type: string
  nullable: boolean
  primaryKey: boolean
  comment: string | null
}

export interface AppDatabaseTable {
  name: string
  kind: 'TABLE' | 'VIEW'
  comment: string | null
  columns: AppDatabaseColumn[]
}

/** ADB-02 응답. 스키마 public의 테이블 · 뷰(이름순, 최대 300개) */
export interface AppDatabaseTables {
  env: AppDbEnv
  tables: AppDatabaseTable[]
  truncated: boolean
}

/** SQL-02 응답 */
export interface AppSqlResult {
  env: AppDbEnv
  /** 조회 결과가 있으면 true. 아니면 rowCount가 바뀐 행 수입니다. */
  hasResultSet: boolean
  columns: { name: string; type: string }[]
  /** 셀 값은 문자열 또는 null(NULL) */
  rows: (string | null)[][]
  rowCount: number
  /** 500행 · 셀 1,000자 · 응답 2MB를 넘어 줄였으면 true */
  truncated: boolean
  durationMs: number
  /** 공개 DB에서 쓰기면 true, 조회면 false. 테스트 DB는 null */
  write: boolean | null
}

/** SQL-03 실행 기록 한 건. 담당자 콘솔(RW)과 관리자 콘솔(ADMIN) 기록이 함께 나옵니다. */
export interface AppSqlAudit {
  auditId: number
  env: AppDbEnv
  memberId: number
  memberName: string
  account: 'RW' | 'ADMIN'
  statement: string
  write: boolean | null
  rowCount: number | null
  durationMs: number | null
  /** 성공은 00000, 실행 전에 거절했으면 null */
  sqlState: string | null
  executedAt: string
}

/** ADB-03 응답. 크기는 인덱스 · TOAST를 포함한 바이트입니다. */
export interface AppDbVacuumResult {
  env: AppDbEnv
  table: string
  beforeBytes: number
  afterBytes: number
  /** 정리한 뒤의 DB 전체 크기 */
  databaseSizeBytes: number
  durationMs: number
}

/** 공개 DB 쓰기 문장이라 확인이 필요함 */
export const WRITE_CONFIRM_REQUIRED = 'ERR-ADB-03'

const base = (projectId: number) => `/api/v1/admin/projects/${projectId}/database`
const path = (env: AppDbEnv) => env.toLowerCase()

/** ADB-01 앱 DB 상태(관리자 경로) */
export async function getAppDatabase(projectId: number): Promise<AppDatabaseStatus> {
  const body = await request<{ data: AppDatabaseStatus }>(base(projectId))
  return body.data
}

/** ADB-02 테이블 · 컬럼(관리자 경로). 그 환경에 DB가 없으면 ERR-ADB-06입니다. */
export async function getAppDatabaseTables(
  projectId: number,
  env: AppDbEnv,
): Promise<AppDatabaseTables> {
  const body = await request<{ data: AppDatabaseTables }>(`${base(projectId)}/${path(env)}/tables`)
  return body.data
}

/**
 * SQL-02 한 문장 실행(관리 계정, 60초). 실패하면 ApiError이고, DB가 거절했으면 ERR-ADB-05의 fields[0].reason에 DB 메시지가 있습니다.
 * 공개 DB의 쓰기 문장(DDL 포함)은 ERR-ADB-03이므로 확인 창을 거쳐 confirmWrite: true로 다시 부릅니다.
 */
export async function runAdminSql(
  projectId: number,
  env: AppDbEnv,
  sql: string,
  confirmWrite = false,
): Promise<AppSqlResult> {
  const body = await request<{ data: AppSqlResult }>(`${base(projectId)}/${path(env)}/query`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ sql, confirmWrite }),
  })
  return body.data
}

/** ADB-03 공간 정리: 테이블 하나에 VACUUM FULL을 실행합니다. 화면이 테이블마다 차례로 부릅니다. */
export async function vacuumAppTable(
  projectId: number,
  env: AppDbEnv,
  table: string,
): Promise<AppDbVacuumResult> {
  const body = await request<{ data: AppDbVacuumResult }>(
    `${base(projectId)}/${path(env)}/vacuum`,
    {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ table }),
    },
  )
  return body.data
}

/** SQL-03 실행 기록(최근 20건, 관리자 경로) */
export async function getAppSqlLogs(projectId: number, env: AppDbEnv): Promise<AppSqlAudit[]> {
  const params = new URLSearchParams({ env: path(env), page: '1', size: '20' })
  const body = await request<{ data: AppSqlAudit[] }>(`${base(projectId)}/query-logs?${params}`)
  return body.data
}
