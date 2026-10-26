import type { createSession } from './session'

/**
 * 화면을 열기 전에 로그인을 확인합니다. 로그인하지 않았거나 확인하지 못하면 배포 포털의 로그인 화면으로 보내고
 * 운영 관리 화면은 하나도 그리지 않습니다(S15P31A406-253).
 */
export async function checkLogin(session: ReturnType<typeof createSession>) {
  if (!session.loginRequired) return true
  try {
    await session.accessToken()
    return true
  } catch {
    session.redirectToLogin()
    return false
  }
}
