import type { RouteLocationRaw } from 'vue-router'
import type { ProjectDetail } from '@/api/project'

export type AppEnvironment = 'live' | 'preview'
export const APP_STATUS_MESSAGE = 'gscode:app-status'
export const PORTAL_RETURN_PARAM = '__gscode_portal'

export function appViewRoute(projectId: number, environment: AppEnvironment): RouteLocationRaw {
  return `/apps/${projectId}/view?environment=${environment}`
}

/** 앱은 별도 출처에서 실행합니다. 포털 자신이나 스크립트 주소를 iframe에 넣지 않습니다. */
export function appFrameUrl(
  project: ProjectDetail,
  environment: AppEnvironment,
  portalOrigin: string,
) {
  const url = new URL(environment === 'preview' ? project.devServiceUrl : project.serviceUrl)
  if (
    !['https:', 'http:'].includes(url.protocol) ||
    url.username ||
    url.password ||
    url.origin === portalOrigin ||
    (url.protocol !== 'https:' && !url.hostname.endsWith('.localhost'))
  )
    throw new Error('앱 주소를 확인하지 못했습니다.')
  return url
}

/** 오류 페이지가 보낸 상태만 받습니다. 다른 창이나 다른 앱의 메시지는 무시합니다. */
export function appFrameStatus(
  event: Pick<MessageEvent, 'data' | 'origin' | 'source'>,
  frame: Window | null | undefined,
  origin: string,
): number | null {
  if (!frame || event.source !== frame || event.origin !== origin) return null
  const data: unknown = event.data
  if (typeof data !== 'object' || data === null) return null
  const value = data as { type?: unknown; status?: unknown }
  return value.type === APP_STATUS_MESSAGE &&
    typeof value.status === 'number' &&
    [401, 403, 404, 503].includes(value.status)
    ? value.status
    : null
}
