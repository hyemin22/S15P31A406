// 운영 관리 화면의 로그인 확인(S15P31A406-253)과 관리자 확인(S15P31A406-262). 로그인 화면은 배포 포털에 있고, 두 화면은 같은 인증 서버의
// 중앙 브라우저 세션(호스트 전용 쿠키)을 씁니다. 그 세션으로 플랫폼 액세스 JWT를 받아 메모리에만 두고 API에 붙입니다(ADR 0016).
// VITE_AUTH_BASE_URL이 없으면(로컬 npm run dev) 로그인을 확인하지 않고, 개발 서버 프록시의 X-Member-Id 로컬 모드를 씁니다.

const REFRESH_MARGIN_MS = 30_000
/** 탭이 다시 보일 때 세션을 다시 확인하는 최소 간격입니다. 포털(deployment/frontend auth/session.ts)과 같습니다. */
const RECHECK_INTERVAL_MS = 30_000

export class LoginRequiredError extends Error {
  constructor() {
    super('로그인이 필요합니다.')
    this.name = 'LoginRequiredError'
  }
}

export function createSession(
  authBaseUrl: string,
  portalUrl: string,
  navigate: (url: string) => void = (url) => window.location.assign(url),
  currentUrl: () => string = () => window.location.href,
) {
  let accessToken: string | null = null
  let expiresAt = 0
  let roles: string[] = []
  let pending: Promise<string> | undefined
  let checkedAt = 0

  function origin(value: string) {
    const url = new URL(value)
    if (url.protocol !== 'https:' || url.username || url.password || url.search || url.hash) {
      throw new Error('인증 서버 연결 설정이 올바르지 않습니다.')
    }
    return url.origin
  }

  // 만료 전에 다시 받을 때를 정하려고 exp를, 관리자 화면을 열지 정하려고 roles를 읽습니다. 서명 검증과 실제 권한 판단은 API 서버가 합니다.
  function readClaims(token: string) {
    const encoded = token.split('.')[1] ?? ''
    const json = atob(encoded.replace(/-/g, '+').replace(/_/g, '/'))
    const claims = JSON.parse(json)
    if (typeof claims.exp !== 'number') throw new Error('인증 응답을 확인할 수 없습니다.')
    const tokenRoles: unknown[] = Array.isArray(claims.roles) ? claims.roles : []
    return {
      expiresAt: claims.exp * 1000,
      roles: tokenRoles.filter((role): role is string => typeof role === 'string'),
    }
  }

  async function issue(): Promise<string> {
    const response = await fetch(`${origin(authBaseUrl)}/api/v1/auth/browser-token`, {
      method: 'POST',
      credentials: 'include',
      headers: { 'X-CSRF-Protection': '1' },
      signal: AbortSignal.timeout(12000),
    })
    checkedAt = Date.now()
    if (response.status === 401) throw new LoginRequiredError()
    if (!response.ok) throw new Error('로그인 상태를 확인하지 못했습니다.')
    const token: unknown = (await response.json())?.data?.accessToken
    if (typeof token !== 'string') throw new Error('인증 응답을 확인할 수 없습니다.')
    const claims = readClaims(token)
    accessToken = token
    expiresAt = claims.expiresAt
    roles = claims.roles
    return token
  }

  function reissue() {
    pending ??= issue().finally(() => {
      pending = undefined
    })
    return pending
  }

  function redirectToLogin(returnTo: string | null = currentUrl()) {
    accessToken = null
    const login = new URL('/login', origin(portalUrl))
    if (returnTo) login.searchParams.set('continue', new URL(returnTo, currentUrl()).href)
    navigate(login.toString())
  }

  return {
    loginRequired: Boolean(authBaseUrl),
    /** 로그인했으면 액세스 토큰을, 로그인하지 않았으면 LoginRequiredError를 던집니다. */
    accessToken(): Promise<string> {
      if (accessToken && expiresAt - REFRESH_MARGIN_MS > Date.now())
        return Promise.resolve(accessToken)
      return reissue()
    },
    /** 마지막으로 받은 토큰의 역할에 관리자가 있는지 알려 줍니다. accessToken()을 받은 뒤에 부릅니다. */
    isAdmin() {
      return roles.includes('ADMIN')
    },
    /** 배포 포털의 첫 화면 주소입니다. */
    portalHome() {
      return new URL('/', origin(portalUrl)).toString()
    },
    /**
     * 배포 포털의 로그인 화면으로 보냅니다. returnTo(기본은 지금 주소)를 continue로 넘겨 로그인한 뒤 그 화면으로 돌아옵니다(S15P31A406-431).
     * 직접 로그아웃할 때처럼 null이면 넘기지 않고, 로그인하면 관리자는 운영 관리 앱 관리로, 나머지는 포털로 갑니다.
     */
    redirectToLogin,
    /**
     * 탭이 다시 보이면 인증 서버 세션이 남아 있는지 다시 확인합니다. 포털에서 로그아웃해도 출처가 달라 알림이 오지 않으므로,
     * 끝났으면 메모리의 토큰이 남아 있어도 로그인으로 보냅니다(S15P31A406-431). 연결 실패는 다음 API 호출에 맡깁니다.
     * 멈추는 함수를 돌려줍니다.
     */
    watchLogout() {
      const recheck = () => {
        if (document.visibilityState !== 'visible' || Date.now() - checkedAt <= RECHECK_INTERVAL_MS)
          return
        reissue().catch((cause: unknown) => {
          if (cause instanceof LoginRequiredError) redirectToLogin()
        })
      }
      window.addEventListener('focus', recheck)
      document.addEventListener('visibilitychange', recheck)
      return () => {
        window.removeEventListener('focus', recheck)
        document.removeEventListener('visibilitychange', recheck)
      }
    },
  }
}

let session: ReturnType<typeof createSession> | undefined
export function getSession() {
  return (session ??= createSession(
    import.meta.env.VITE_AUTH_BASE_URL || '',
    import.meta.env.VITE_PORTAL_URL || '',
  ))
}
