// 앱 서버 로그(LOG-01) API. 운영 관리가 Loki에서 읽은 로그를 배포 플랫폼이 묶고 비밀값을 가려 돌려줍니다(S15P31A406-337).

import { get } from './http'

/** 로그를 볼 환경. 확인용(DEV)과 공개(PROD)입니다. */
export type AppLogEnv = 'DEV' | 'PROD'

/** 조회 기간 */
export type AppLogRange = '1h' | '24h' | '7d'

/** 로그 한 줄의 중요도 */
export type AppLogLevel = 'ERROR' | 'WARN' | 'INFO' | 'DEBUG' | 'TRACE'

/** 이 중요도 이상만 봅니다. ALL은 모든 중요도입니다. */
export type AppLogLevelFilter = 'ERROR' | 'WARN' | 'INFO' | 'ALL'

/** 같은 오류를 묶은 로그. 서버가 비밀값(토큰·비밀번호)을 가려서 줍니다. */
export interface AppLogEntry {
  level: AppLogLevel
  /** BE는 서버 로그, FE는 브라우저 오류를 백엔드가 받아 남긴 로그(G-12)입니다. */
  source: 'BE' | 'FE'
  logger: string | null
  message: string
  /** 예외 스택. 길면 서버가 줄여서 줍니다. */
  stackTrace: string | null
  /** 기간 안에 같은 로그가 나온 횟수 */
  count: number
  firstAt: string
  lastAt: string
}

/** LOG-01 응답. 지금 그 환경에 배포된 이미지의 로그만 담습니다. */
export interface AppLogs {
  projectId: number
  projectName: string
  appType: 'FE_ONLY' | 'FE_BE' | 'FE_BE_DB'
  env: AppLogEnv
  imageName: string
  range: AppLogRange
  level: AppLogLevelFilter
  from: string
  to: string
  /** 기간 안의 중요도별 줄 수(레벨 필터와 관계없음) */
  counts: Record<AppLogLevel, number>
  /** 최근에 나온 것부터 */
  entries: AppLogEntry[]
  /** 읽은 줄 수. limit에 닿았으면 truncated가 true입니다. */
  scannedLines: number
  truncated: boolean
}

export interface AppLogQuery {
  env: AppLogEnv
  range?: AppLogRange
  level?: AppLogLevelFilter
  limit?: number
}

/**
 * LOG-01 앱 서버 로그. 담당 현업자와 관리자만 볼 수 있습니다.
 * 정적 앱은 ERR-LOG-01, 그 환경에 배포가 없으면 ERR-LOG-02, 로그 저장소가 준비되지 않았으면 ERR-LOG-03(503)입니다.
 */
export function getAppLogs(projectId: number, query: AppLogQuery): Promise<AppLogs> {
  const params = new URLSearchParams({ env: query.env })
  if (query.range) params.set('range', query.range)
  if (query.level) params.set('level', query.level)
  if (query.limit !== undefined) params.set('limit', String(query.limit))
  return get<AppLogs>(`/projects/${projectId}/logs?${params}`)
}
