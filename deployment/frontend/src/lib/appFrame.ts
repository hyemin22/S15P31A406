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

/**
 * 인증 서버가 iframe 안 앱 로그인에 중앙 로그인(Entra)이 필요하다고 알릴 때 붙이는 사유입니다(S15P31A406-362).
 * auth의 AppErrorPage.LOGIN_REQUIRED와 같은 값입니다.
 */
export const LOGIN_REQUIRED_REASON = 'login-required'

export interface AppFrameStatus {
  status: number
  /** 인증 서버가 보낸 「로그인 필요」(중앙 세션 없음)일 때만 true. 포털이 창 전체를 앱 주소로 옮깁니다. */
  loginRequired: boolean
}

/** 인증 서버 출처. 설정이 없거나 https가 아니면 null이고, 그때는 인증 서버의 알림을 받지 않습니다. */
export function authServerOrigin(value: string | undefined = import.meta.env.VITE_AUTH_BASE_URL) {
  try {
    const url = new URL(value || '')
    return url.protocol === 'https:' && !url.username && !url.password ? url.origin : null
  } catch {
    return null
  }
}

/**
 * 오류 페이지가 보낸 상태만 받습니다. 다른 창이나 다른 앱의 메시지는 무시합니다.
 * 앱 로그인 왕복은 iframe 안에서 인증 서버를 거치므로(S15P31A406-362) 인증 서버 출처의 오류 페이지도 받습니다.
 */
export function appFrameStatus(
  event: Pick<MessageEvent, 'data' | 'origin' | 'source'>,
  frame: Window | null | undefined,
  origin: string,
  authOrigin: string | null = null,
): AppFrameStatus | null {
  if (!frame || event.source !== frame || (event.origin !== origin && event.origin !== authOrigin))
    return null
  const data: unknown = event.data
  if (typeof data !== 'object' || data === null) return null
  const value = data as { type?: unknown; status?: unknown; reason?: unknown }
  if (
    value.type !== APP_STATUS_MESSAGE ||
    typeof value.status !== 'number' ||
    ![401, 403, 404, 503].includes(value.status)
  )
    return null
  return {
    status: value.status,
    loginRequired:
      event.origin === authOrigin && value.status === 401 && value.reason === LOGIN_REQUIRED_REASON,
  }
}
