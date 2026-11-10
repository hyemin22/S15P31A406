import type { LocationQuery, RouteLocationNormalized, RouteMeta } from 'vue-router'
import type { createSession } from './session'
import {
  authorizeContinueUrl,
  rememberAuthorizeContinue,
  takeAuthorizeContinue,
} from './authorizeContinue'
import { opsUrl } from '@/router/movedToOps'
import { requestNewMemberOnboarding } from '@/lib/onboarding'

// 관리자 전용 화면(사용자 · 역할, 앱 관리, 데이터 소스)은 운영 관리로 옮겨 포털에는 승인 화면의 제한만 남았습니다.
export function hasRequiredRole(roles: string[], meta: RouteMeta) {
  return !meta.reviewOnly || roles.some((role) => role === 'REVIEWER' || role === 'ADMIN')
}

/**
 * 라우트 접근을 확인합니다. AI 도구 연결 중 인증 서버가 /login?continue=<인가 주소>로 보내면 그 주소를 기억했다가,
 * 로그인한 뒤 화면 대신 인가 주소로 돌아갑니다(ADR 0020). 운영 관리가 보던 주소를 continue로 보내면 그 주소로 돌아갑니다(S15P31A406-431).
 * 오류 화면(/errors/:status, 알 수 없는 경로의 404)도 로그인해야 보입니다. 없는 앱 주소의 주소창 이동도
 * 게이트웨이가 /errors/404로 보내므로, 로그인하지 않은 사람은 404 화면 대신 로그인 화면을 봅니다(S15P31A406-253).
 * 로그인한 뒤 첫 화면은 관리자면 운영 관리의 앱 관리(S15P31A406-306, 운영 관리 주소가 없으면 앱 만들기), 나머지는 앱 만들기(/dashboard)입니다.
 */
export async function checkAccess(
  session: ReturnType<typeof createSession>,
  to: Pick<RouteLocationNormalized, 'name' | 'meta'> & { query?: LocationQuery },
  authBaseUrl: string = import.meta.env.VITE_AUTH_BASE_URL || '',
  navigate: (url: string) => void = (url) => window.location.assign(url),
  opsBaseUrl: string = import.meta.env.VITE_OPS_URL || '',
) {
  if (to.name === 'auth') {
    const next = authorizeContinueUrl(to.query?.continue, authBaseUrl, opsBaseUrl)
    if (next) rememberAuthorizeContinue(next)
  }
  await session.ensure()
  if (to.meta.requiresAuth && !session.info.value) return { name: 'auth', replace: true }
  if (!hasRequiredRole(session.info.value?.roles ?? [], to.meta)) {
    return { name: 'forbidden', replace: true }
  }
  if ((to.name === 'auth' || to.name === 'auth-callback') && session.info.value) {
    // URL 값은 안내 전용입니다. 인증한 회원과 대조하고, 일반 로그인에서는 기록을 만들지 않습니다.
    if (to.name === 'auth-callback' && to.query?.newMember === session.info.value.memberId) {
      requestNewMemberOnboarding(session.info.value.memberId)
    }
    const next = takeAuthorizeContinue(authBaseUrl, Date.now(), opsBaseUrl)
    if (next) {
      navigate(next)
      return false
    }
    const adminHome = session.info.value.roles.includes('ADMIN') ? opsUrl('/services') : null
    if (adminHome) {
      navigate(adminHome)
      return false
    }
    // 로그인 뒤 첫 화면은 앱 스토어입니다(S15P31A406-365). 관리자는 운영 관리의 운영 현황으로 갑니다.
    return { name: 'app-store', replace: true }
  }
  return true
}
