import { ref } from 'vue'
import { clearOnboardingRequest, requestNewMemberOnboarding } from '@/lib/onboarding'

const AUTH_CONFIGURATION_ERROR =
  '인증 서버 연결 설정이 올바르지 않습니다. 관리자에게 문의해 주세요.'

/** 로그인한 Entra 테넌트입니다. 같은 사람이라도 회사·개발용 계정은 서로 다른 회원입니다. */
export type IdentityProvider = 'CORP' | 'DEV'
const IDENTITY_PROVIDERS: readonly string[] = ['CORP', 'DEV']
const isIdentityProvider = (value: unknown): value is IdentityProvider =>
  typeof value === 'string' && IDENTITY_PROVIDERS.includes(value)

export interface LoginInfo {
  memberId: string
  name: string
  email: string
  employeeNo: string | null
  department: string | null
  roles: string[]
  expiresAt: number
  /** 옛 형식 회원이거나 꺼진 테넌트면 null입니다. */
  identityProvider?: IdentityProvider | null
}

// 클레임은 화면 표시 전용입니다. 실제 접근 권한은 API 서버가 검증합니다.
function readInfo(
  token: string,
): Omit<LoginInfo, 'name' | 'email' | 'employeeNo' | 'department' | 'identityProvider'> {
  const encoded = token.split('.')[1]
  if (!encoded) throw new Error('인증 응답을 확인할 수 없습니다.')
  const base64 = encoded.replace(/-/g, '+').replace(/_/g, '/')
  const bytes = Uint8Array.from(atob(base64), (character) => character.charCodeAt(0))
  const claims = JSON.parse(new TextDecoder().decode(bytes))
  if (
    typeof claims.sub !== 'string' ||
    !Array.isArray(claims.roles) ||
    !claims.roles.every((role: unknown) => typeof role === 'string') ||
    typeof claims.exp !== 'number'
  ) {
    throw new Error('인증 응답을 확인할 수 없습니다.')
  }
  return { memberId: claims.sub, roles: claims.roles, expiresAt: claims.exp * 1000 }
}

export function createSession(baseUrl: string) {
  const info = ref<LoginInfo | null>(null)
  const busy = ref(false)
  // 로그아웃 중인지. 배경 재확인(restore)이 busy를 켜도 로그아웃 버튼은 잠그지 않습니다(S15P31A406-374).
  const loggingOut = ref(false)
  const error = ref('')
  const notice = ref('')
  const initialized = ref(false)
  // Access JWT는 메모리에만 보관합니다. 호스트 전용 브라우저 쿠키는 브라우저가 관리합니다.
  let accessToken: string | null = null
  let timer: ReturnType<typeof setTimeout> | undefined
  let pending: Promise<void> | undefined
  let synchronization: Promise<void> | undefined
  let disposed = false
  let epoch = 0
  let checkedAt = 0
  const channel =
    typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel('gscode-auth')

  function clear() {
    clearOnboardingRequest()
    epoch += 1
    clearTimeout(timer)
    accessToken = null
    info.value = null
  }

  channel?.addEventListener('message', (event) => {
    if (event.data === 'logout') {
      clear()
      initialized.value = true
      notice.value = '다른 탭에서 로그아웃했습니다.'
    } else if (event.data === 'login') {
      synchronizeLogin()
    }
  })

  function synchronizeLogin() {
    const previous = synchronization ?? pending ?? Promise.resolve()
    const revision = ++epoch
    clearTimeout(timer)
    accessToken = null
    initialized.value = false
    // 확인 중에는 화면의 사용자 정보를 유지하고, API는 최신 인증 복원을 기다립니다.
    const next = previous
      .then(() => {
        if (!disposed && revision === epoch) return restore(false)
      })
      .finally(() => {
        if (synchronization === next) synchronization = undefined
      })
    synchronization = next
  }

  function authOrigin() {
    try {
      const url = new URL(baseUrl)
      if (url.protocol !== 'https:' || url.username || url.password || url.search || url.hash) {
        throw new Error(AUTH_CONFIGURATION_ERROR)
      }
      return url.origin
    } catch {
      throw new Error(AUTH_CONFIGURATION_ERROR)
    }
  }

  function endpoint(path: string) {
    return `${authOrigin()}/api/v1/auth/${path}`
  }

  async function authRequest(url: string, options: RequestInit) {
    try {
      return await fetch(url, options)
    } catch {
      throw new Error('인증 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.')
    }
  }

  async function post(path: string) {
    return authRequest(endpoint(path), {
      method: 'POST',
      credentials: 'include',
      headers: { 'X-CSRF-Protection': '1' },
      signal: AbortSignal.timeout(12000),
    })
  }

  function schedule() {
    clearTimeout(timer)
    if (!info.value || disposed) return
    timer = setTimeout(
      () => void restore(),
      Math.max(1000, info.value.expiresAt - Date.now() - 30000),
    )
  }

  // 브라우저 세션은 회전하지 않아 서로 다른 출처의 탭도 안전하게 액세스 토큰을 발급받습니다.
  async function serialize(action: () => Promise<void>) {
    if (navigator.locks) await navigator.locks.request('gscode-browser-session', action)
    else await action()
  }

  function restore(notify = true): Promise<void> {
    if (pending) return pending
    busy.value = true
    error.value = ''
    const startedAt = epoch
    const previousMember = info.value?.memberId
    pending = serialize(async () => {
      if (disposed || startedAt !== epoch) return
      const response = await post('browser-token')
      if (disposed || startedAt !== epoch) return
      checkedAt = Date.now()
      if (response.status === 401) {
        const wasLoggedIn = info.value !== null
        clear()
        if (wasLoggedIn) {
          notice.value = '로그인이 만료되었습니다. 다시 로그인해 주세요.'
        }
        channel?.postMessage('logout')
        return
      }
      if (!response.ok)
        throw new Error('로그인 상태를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.')
      const body = await response.json()
      if (disposed || startedAt !== epoch) return
      if (typeof body.data?.accessToken !== 'string')
        throw new Error('인증 응답을 확인할 수 없습니다.')
      const nextInfo = readInfo(body.data.accessToken)
      if (nextInfo.expiresAt <= Date.now()) throw new Error('로그인이 만료되었습니다.')
      const profileResponse = await authRequest(`${authOrigin()}/api/v1/users/me`, {
        headers: { Authorization: `Bearer ${body.data.accessToken}` },
        credentials: 'omit',
        cache: 'no-store',
        signal: AbortSignal.timeout(12000),
      })
      if (disposed || startedAt !== epoch) return
      if (profileResponse.status === 401) {
        clear()
        channel?.postMessage('logout')
        notice.value = '로그인 상태가 변경되었습니다. 다시 로그인해 주세요.'
        return
      }
      if (!profileResponse.ok)
        throw new Error('본인 정보를 불러오지 못했습니다. 다시 로그인해 주세요.')
      const profile = (await profileResponse.json()).data
      if (
        String(profile?.memberId) !== nextInfo.memberId ||
        typeof profile?.name !== 'string' ||
        typeof profile?.email !== 'string' ||
        (profile.employeeNo != null && typeof profile.employeeNo !== 'string') ||
        (profile.department != null && typeof profile.department !== 'string') ||
        typeof profile?.role !== 'string' ||
        (profile.identityProvider != null && !isIdentityProvider(profile.identityProvider))
      )
        throw new Error('본인 정보 응답을 확인할 수 없습니다.')
      if (disposed || startedAt !== epoch) return
      if (String(body.data.newMemberId) === nextInfo.memberId) {
        requestNewMemberOnboarding(nextInfo.memberId)
      }
      accessToken = body.data.accessToken
      info.value = {
        ...nextInfo,
        name: profile.name,
        email: profile.email,
        employeeNo: profile.employeeNo ?? null,
        department: profile.department ?? null,
        roles: [profile.role],
        identityProvider: profile.identityProvider ?? null,
      }
      notice.value = ''
      schedule()
      if (notify && previousMember !== nextInfo.memberId) channel?.postMessage('login')
    })
      .catch((cause: unknown) => {
        if (disposed || startedAt !== epoch) return
        clear()
        error.value = cause instanceof Error ? cause.message : '인증 서버에 연결하지 못했습니다.'
      })
      .finally(() => {
        initialized.value = true
        busy.value = false
        pending = undefined
      })
    return pending
  }

  /**
   * provider를 주면 그 테넌트로 로그인합니다. 주지 않으면 인증 서버가 켜진 등록 정보가 하나일 때 바로 보내고,
   * 둘이면 이 로그인 화면으로 돌려보냅니다. appState는 앱 로그인 흐름에서 인증 서버가 넘긴 값입니다.
   */
  function login(provider?: IdentityProvider, appState?: string) {
    try {
      const query = new URLSearchParams()
      if (provider) query.set('provider', provider)
      if (appState) query.set('appState', appState)
      const search = query.toString()
      window.location.assign(endpoint('sso/login') + (search ? `?${search}` : ''))
    } catch {
      error.value = AUTH_CONFIGURATION_ERROR
    }
  }

  /** 켜진 로그인 방식(개발용을 끄면 회사만)입니다. 확인하지 못하면 null을 돌려주고 화면은 기본 버튼 하나를 보입니다. */
  async function providers(): Promise<IdentityProvider[] | null> {
    try {
      const response = await fetch(endpoint('sso/providers'), {
        credentials: 'omit',
        cache: 'no-store',
        signal: AbortSignal.timeout(12000),
      })
      if (!response?.ok) return null
      const data = (await response.json())?.data
      return Array.isArray(data) ? data.filter(isIdentityProvider) : null
    } catch {
      return null
    }
  }

  async function logout() {
    if (loggingOut.value) return
    loggingOut.value = true
    error.value = ''
    clearTimeout(timer)
    try {
      // 창 포커스로 시작된 재확인이 끝날 때까지 기다린 뒤 로그아웃합니다. 예전에는 이때 누른 클릭이 무시됐습니다.
      if (pending) await pending.catch(() => undefined)
      busy.value = true
      await serialize(async () => {
        const response = await post('logout')
        if (response.status !== 204) throw new Error('로그아웃하지 못했습니다. 다시 시도해 주세요.')
        clear()
        channel?.postMessage('logout')
        notice.value = '안전하게 로그아웃했습니다.'
      })
    } catch {
      error.value = '로그아웃하지 못했습니다. 연결을 확인하고 다시 시도해 주세요.'
      schedule()
    } finally {
      busy.value = false
      loggingOut.value = false
    }
  }

  function recheck() {
    if (!disposed && document.visibilityState === 'visible' && Date.now() - checkedAt > 30000)
      void restore()
  }
  window.addEventListener('focus', recheck)
  document.addEventListener('visibilitychange', recheck)

  return {
    info,
    busy,
    loggingOut,
    error,
    notice,
    initialized,
    restore,
    ensure: async () => {
      while (synchronization) await synchronization
      if (pending) await pending
      if (!initialized.value || (info.value && info.value.expiresAt <= Date.now() + 30000)) {
        await restore()
      }
    },
    invalidate: () => {
      clear()
      initialized.value = true
      notice.value = '로그인 상태가 변경되었습니다. 다시 로그인해 주세요.'
      channel?.postMessage('logout')
    },
    login,
    providers,
    logout,
    getAccessToken: () => accessToken,
    dispose: () => {
      disposed = true
      clear()
      channel?.close()
      window.removeEventListener('focus', recheck)
      document.removeEventListener('visibilitychange', recheck)
    },
  }
}
