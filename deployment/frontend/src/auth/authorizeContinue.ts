// AI 도구 연결(ADR 0020) 중 로그인이 필요하면 인증 서버가 /login?continue=<인가 주소>로 보냅니다.
// 로그인한 뒤 그 인가 주소로 돌아가야 동의 화면이 이어지므로 탭 저장소에 잠시 둡니다.
// 운영 관리도 로그인이 필요하면 /login?continue=<보던 운영 관리 주소>로 보내, 로그인 뒤 그 화면으로 돌아갑니다(S15P31A406-431).
const KEY = 'gscode-authorize-continue'
const AUTHORIZE_PATH = '/oauth2/authorize'
/** 로그인을 마치지 않고 떠난 탭에서 나중에 엉뚱하게 돌아가지 않도록 10분만 둡니다. */
const MAX_AGE_MS = 10 * 60 * 1000

function httpsOrigin(value: string): string | null {
  try {
    const url = new URL(value)
    return url.protocol === 'https:' ? url.origin : null
  } catch {
    return null
  }
}

/**
 * 인증 서버의 인가 엔드포인트 주소와 운영 관리(VITE_OPS_URL)와 출처가 같은 주소만 받습니다.
 * 다른 주소로 보내는 열린 리디렉션을 막습니다.
 */
export function authorizeContinueUrl(
  value: unknown,
  authBaseUrl: string,
  opsBaseUrl: string = import.meta.env.VITE_OPS_URL || '',
): string | null {
  if (typeof value !== 'string' || !value) return null
  try {
    const url = new URL(value)
    if (url.username || url.password) return null
    const ops = opsBaseUrl ? httpsOrigin(opsBaseUrl) : null
    if (ops && url.origin === ops) return url.href
    const auth = new URL(authBaseUrl)
    if (url.origin !== auth.origin || url.pathname !== AUTHORIZE_PATH || url.hash) return null
    return url.href
  } catch {
    return null
  }
}

export function rememberAuthorizeContinue(url: string, now = Date.now()) {
  sessionStorage.setItem(KEY, JSON.stringify({ url, savedAt: now }))
}

/** 저장한 주소를 꺼내고 지웁니다. 오래됐거나 다시 확인해 받을 수 있는 주소가 아니면 버립니다. */
export function takeAuthorizeContinue(
  authBaseUrl: string,
  now = Date.now(),
  opsBaseUrl: string = import.meta.env.VITE_OPS_URL || '',
): string | null {
  const stored = sessionStorage.getItem(KEY)
  sessionStorage.removeItem(KEY)
  if (!stored) return null
  try {
    const { url, savedAt } = JSON.parse(stored) as { url?: unknown; savedAt?: unknown }
    if (typeof savedAt !== 'number' || now - savedAt > MAX_AGE_MS || now < savedAt) return null
    return authorizeContinueUrl(url, authBaseUrl, opsBaseUrl)
  } catch {
    return null
  }
}
