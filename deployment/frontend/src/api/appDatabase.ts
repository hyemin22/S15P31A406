// 앱 전용 DB(ADB-01 상태, ADB-02 스키마)와 담당자 SQL 콘솔(SQL-01 실행, SQL-03 실행 기록) API(ADR 0035 10절, S15P31A406-348).
// 실행은 담당 현업자만, 상태 · 스키마 · 기록은 관리자도 봅니다. 서버가 그 환경의 제한 계정(DML만)으로 직접 로그인해 한 문장만 실행합니다.
// 공개 DB는 먼저 읽기 전용으로 실행해 쓰기 문장이면 ERR-ADB-03(409)으로 답하고, 화면이 앱 이름을 확인받은 뒤 confirmWrite로 다시 보냅니다.

import { get, getPage, post, type Page } from './http'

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
  /** 공개 승인 전환 중. 그동안 공개 DB는 조회만 됩니다. */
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

/** SQL-01 응답 */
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

/** SQL-03 실행 기록 한 건 */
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

/** 공개 DB 쓰기 문장이라 확인이 필요함 */
export const WRITE_CONFIRM_REQUIRED = 'ERR-ADB-03'

const path = (env: AppDbEnv) => env.toLowerCase()

/** ADB-01 앱 DB 상태 */
export function getAppDatabase(projectId: number): Promise<AppDatabaseStatus> {
  return get<AppDatabaseStatus>(`/projects/${projectId}/database`)
}

/** ADB-02 테이블 · 컬럼. 그 환경에 DB가 없으면 ERR-ADB-06입니다. */
export function getAppDatabaseTables(projectId: number, env: AppDbEnv): Promise<AppDatabaseTables> {
  return get<AppDatabaseTables>(`/projects/${projectId}/database/${path(env)}/tables`)
}

/**
 * SQL-01 한 문장 실행(담당 현업자만). 실패하면 ApiError이고, DB가 거절했으면 ERR-ADB-05의 fields[0].reason에 DB 메시지가 있습니다.
 * 공개 DB의 쓰기 문장은 ERR-ADB-03이므로 확인 창을 거쳐 confirmWrite: true로 다시 부릅니다.
 */
export function runAppSql(
  projectId: number,
  env: AppDbEnv,
  sql: string,
  confirmWrite = false,
): Promise<AppSqlResult> {
  return post<AppSqlResult>(`/projects/${projectId}/database/${path(env)}/query`, {
    sql,
    confirmWrite,
  })
}

/** SQL-03 실행 기록(최근 것부터) */
export function getAppSqlLogs(
  projectId: number,
  env: AppDbEnv,
  page = 1,
  size = 20,
): Promise<Page<AppSqlAudit>> {
  const params = new URLSearchParams({ env: path(env), page: String(page), size: String(size) })
  return getPage<AppSqlAudit>(`/projects/${projectId}/database/query-logs?${params}`)
}
