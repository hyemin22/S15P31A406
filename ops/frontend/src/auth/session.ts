// 운영 관리 화면의 로그인 확인(S15P31A406-253)과 관리자 확인(S15P31A406-262). 로그인 화면은 배포 포털에 있고, 두 화면은 같은 인증 서버의
// 중앙 브라우저 세션(호스트 전용 쿠키)을 씁니다. 그 세션으로 플랫폼 액세스 JWT를 받아 메모리에만 두고 API에 붙입니다(ADR 0016).
// VITE_AUTH_BASE_URL이 없으면(로컬 npm run dev) 로그인을 확인하지 않고, 개발 서버 프록시의 X-Member-Id 로컬 모드를 씁니다.

const REFRESH_MARGIN_MS = 30_000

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
) {
  let accessToken: string | null = null
  let expiresAt = 0
  let roles: string[] = []
  let pending: Promise<string> | undefined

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

  return {
    loginRequired: Boolean(authBaseUrl),
    /** 로그인했으면 액세스 토큰을, 로그인하지 않았으면 LoginRequiredError를 던집니다. */
    accessToken(): Promise<string> {
      if (accessToken && expiresAt - REFRESH_MARGIN_MS > Date.now())
        return Promise.resolve(accessToken)
      pending ??= issue().finally(() => {
        pending = undefined
      })
      return pending
    },
    /** 마지막으로 받은 토큰의 역할에 관리자가 있는지 알려 줍니다. accessToken()을 받은 뒤에 부릅니다. */
    isAdmin() {
      return roles.includes('ADMIN')
    },
    /** 배포 포털의 첫 화면 주소입니다. */
    portalHome() {
      return new URL('/', origin(portalUrl)).toString()
    },
    /** 배포 포털의 로그인 화면으로 보냅니다. 로그인하면 관리자는 운영 관리 앱 관리로, 나머지는 포털 대시보드로 갑니다. */
    redirectToLogin() {
      accessToken = null
      navigate(new URL('/login', origin(portalUrl)).toString())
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
