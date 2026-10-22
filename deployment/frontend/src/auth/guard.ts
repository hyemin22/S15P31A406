import type { LocationQuery, RouteLocationNormalized, RouteMeta } from 'vue-router'
import type { createSession } from './session'
import {
  authorizeContinueUrl,
  rememberAuthorizeContinue,
  takeAuthorizeContinue,
} from './authorizeContinue'

export function hasRequiredRole(roles: string[], meta: RouteMeta) {
  return (
    (!meta.adminOnly || roles.includes('ADMIN')) &&
    (!meta.reviewOnly || roles.some((role) => role === 'REVIEWER' || role === 'ADMIN'))
  )
}

/**
 * 라우트 접근을 확인합니다. AI 도구 연결 중 인증 서버가 /login?continue=<인가 주소>로 보내면 그 주소를 기억했다가,
 * 로그인한 뒤 화면 대신 인가 주소로 돌아갑니다(ADR 0020).
 */
export async function checkAccess(
  session: ReturnType<typeof createSession>,
  to: Pick<RouteLocationNormalized, 'name' | 'meta'> & { query?: LocationQuery },
  authBaseUrl: string = import.meta.env.VITE_AUTH_BASE_URL || '',
  navigate: (url: string) => void = (url) => window.location.assign(url),
) {
  if (to.meta.publicError) return true
  if (to.name === 'auth') {
    const next = authorizeContinueUrl(to.query?.continue, authBaseUrl)
    if (next) rememberAuthorizeContinue(next)
  }
  await session.ensure()
  if (to.meta.requiresAuth && !session.info.value) return { name: 'auth', replace: true }
  if (!hasRequiredRole(session.info.value?.roles ?? [], to.meta)) {
    return { name: 'forbidden', replace: true }
  }
  if ((to.name === 'auth' || to.name === 'auth-callback') && session.info.value) {
    const next = takeAuthorizeContinue(authBaseUrl)
    if (next) {
      navigate(next)
      return false
    }
    return {
      name: session.info.value.roles.includes('ADMIN') ? 'user-management' : 'dashboard',
      replace: true,
    }
  }
  return true
}
