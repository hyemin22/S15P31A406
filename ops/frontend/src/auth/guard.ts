import type { RouteLocationNormalized, RouteLocationRaw } from 'vue-router'
import type { createSession } from './session'

/** 관리자가 아닐 때 보여 줄 권한 없음 화면의 라우트 이름입니다. */
export const FORBIDDEN_ROUTE = 'forbidden'

/**
 * 화면을 열기 전에 로그인과 관리자 역할을 확인합니다. 로그인하지 않았거나 확인하지 못하면 배포 포털의 로그인 화면으로 보내고
 * 운영 관리 화면은 하나도 그리지 않습니다(S15P31A406-253). 로그인한 뒤에는 열려던 화면으로 돌아옵니다(S15P31A406-431). 관리자가 아니면 권한 없음 화면만 보여 줍니다(S15P31A406-262).
 * 화면을 막는 것은 편의이고, 실제 권한은 API 서버가 확인합니다.
 */
export async function checkAccess(
  session: ReturnType<typeof createSession>,
  to: Pick<RouteLocationNormalized, 'name'> & { fullPath?: string },
): Promise<boolean | RouteLocationRaw> {
  if (session.loginRequired) {
    try {
      await session.accessToken()
    } catch {
      session.redirectToLogin(to.fullPath)
      return false
    }
  }
  const admin = !session.loginRequired || session.isAdmin()
  if (to.name === FORBIDDEN_ROUTE) return admin ? '/' : true
  return admin || { name: FORBIDDEN_ROUTE }
}
