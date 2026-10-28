// 헤더 사용자 메뉴(S15P31A406-266). 배포 포털 헤더와 같이 이름·역할을 보여 주고, 내 정보(포털 /account)와 로그아웃을 둡니다.
// 이름·역할은 포털과 같은 인증 서버의 본인 정보 API로, 로그아웃은 포털과 같은 인증 서버 로그아웃으로 처리합니다.
// 로그인 확인(session.ts)이 꺼진 로컬 모드(VITE_AUTH_BASE_URL 없음)에서는 사용자 메뉴를 쓰지 않습니다.
import { getSession } from './session'

export type UserRole = 'DEVELOPER' | 'REVIEWER' | 'ADMIN'
export const roleLabels: Record<UserRole, string> = {
  DEVELOPER: '현업자',
  REVIEWER: '승인자',
  ADMIN: '관리자',
}

export interface Profile {
  name: string
  role: string
  /** 사번. 알림 채널 확인의 받는 사람 "나 · 사번"에 씁니다. 응답에 없으면 null입니다. */
  employeeNo: string | null
}

function origin(value: string | undefined): string | null {
  if (!value) return null
  try {
    const url = new URL(value)
    if (url.protocol !== 'https:' || url.username || url.password || url.search || url.hash) {
      return null
    }
    return url.origin
  } catch {
    return null
  }
}

/** 배포 포털 화면 주소(포털 주소 + 경로). 포털 주소가 없으면 null */
export function portalPageUrl(
  path: string,
  portalUrl = import.meta.env.VITE_PORTAL_URL,
): string | null {
  const portal = origin(portalUrl)
  return portal ? `${portal}${path}` : null
}

/** 배포 포털의 내 정보 화면 주소. 포털 주소가 없으면 null */
export function accountUrl(portalUrl = import.meta.env.VITE_PORTAL_URL): string | null {
  return portalPageUrl('/account', portalUrl)
}

/** 화면 표시용 역할 이름 */
export function roleName(role: string): string {
  return roleLabels[role as UserRole] ?? role
}

/** 로그인한 사람의 이름·역할. 로컬 모드이거나 불러오지 못하면 null입니다(헤더는 사용자 메뉴를 숨깁니다). */
export async function loadProfile(
  authBaseUrl = import.meta.env.VITE_AUTH_BASE_URL,
): Promise<Profile | null> {
  const auth = origin(authBaseUrl)
  const session = getSession()
  if (!auth || !session.loginRequired) return null
  try {
    const token = await session.accessToken()
    const response = await fetch(`${auth}/api/v1/users/me`, {
      headers: { Authorization: `Bearer ${token}` },
      credentials: 'omit',
      cache: 'no-store',
      signal: AbortSignal.timeout(12000),
    })
    if (!response.ok) return null
    const profile: unknown = (await response.json())?.data
    if (
      typeof profile !== 'object' ||
      profile === null ||
      typeof (profile as Profile).name !== 'string' ||
      typeof (profile as Profile).role !== 'string'
    ) {
      return null
    }
    const employeeNo = (profile as { employeeNo?: unknown }).employeeNo
    return {
      name: (profile as Profile).name,
      role: (profile as Profile).role,
      employeeNo: typeof employeeNo === 'string' ? employeeNo : null,
    }
  } catch {
    return null
  }
}

/**
 * 인증 서버의 중앙 브라우저 세션을 끝내고(포털 로그아웃과 같은 요청) 포털 로그인 화면으로 보냅니다.
 * 열려 있는 포털 탭에도 로그아웃을 알립니다. 실패하면 false를 돌려주고 화면은 그대로 둡니다.
 */
export async function logout(authBaseUrl = import.meta.env.VITE_AUTH_BASE_URL): Promise<boolean> {
  const auth = origin(authBaseUrl)
  if (!auth) return false
  const action = async () => {
    const response = await fetch(`${auth}/api/v1/auth/logout`, {
      method: 'POST',
      credentials: 'include',
      headers: { 'X-CSRF-Protection': '1' },
      signal: AbortSignal.timeout(12000),
    })
    if (response.status !== 204) throw new Error('logout failed')
  }
  try {
    // 포털과 같은 잠금으로 다른 탭의 토큰 발급과 겹치지 않게 합니다.
    if (navigator.locks) await navigator.locks.request('gscode-browser-session', action)
    else await action()
  } catch {
    return false
  }
  if (typeof BroadcastChannel !== 'undefined') {
    const channel = new BroadcastChannel('gscode-auth')
    channel.postMessage('logout')
    channel.close()
  }
  getSession().redirectToLogin()
  return true
}
