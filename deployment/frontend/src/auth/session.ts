import { ref } from 'vue'

export interface LoginInfo {
  memberId: string
  name: string
  email: string
  roles: string[]
  expiresAt: number
}

// 클레임은 화면 표시 전용입니다. 실제 접근 권한은 API 서버가 검증합니다.
function readInfo(token: string): Omit<LoginInfo, 'name' | 'email'> {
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
  const error = ref('')
  const notice = ref('')
  const initialized = ref(false)
  // Access JWT는 메모리에만 보관합니다. Refresh 쿠키는 브라우저가 관리합니다.
  let accessToken: string | null = null
  let timer: ReturnType<typeof setTimeout> | undefined
  let pending: Promise<void> | undefined
  let disposed = false
  let generation = 0
  const channel =
    typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel('gscode-auth')

  function clear() {
    clearTimeout(timer)
    accessToken = null
    info.value = null
  }

  channel?.addEventListener('message', (event) => {
    if (event.data === 'logout') {
      generation++
      clear()
      initialized.value = true
      notice.value = '다른 탭에서 로그아웃했습니다.'
    } else if (event.data === 'login') {
      void synchronizeLogin()
    }
  })

  function endpoint(path: string) {
    const url = new URL(baseUrl)
    if (url.protocol !== 'https:' || url.username || url.password || url.search || url.hash) {
      throw new Error('HTTPS 인증 서버 주소를 설정해 주세요.')
    }
    return `${url.origin}/api/v1/auth/${path}`
  }

  async function post(path: string) {
    return fetch(endpoint(path), {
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

  // 동일 출처의 여러 탭이 하나의 Refresh 쿠키를 동시에 사용하지 않도록 직렬화합니다.
  async function serialize(action: () => Promise<void>) {
    if (!navigator.locks) throw new Error('최신 Chrome 또는 Edge의 HTTPS 환경에서 접속해 주세요.')
    await navigator.locks.request('gscode-refresh-cookie', action)
  }

  async function synchronizeLogin() {
    const version = ++generation
    initialized.value = false
    await pending
    if (disposed || generation !== version) return
    // 다른 탭이 보낸 알림에는 재전파하지 않아 갱신 알림이 반복되지 않게 합니다.
    await restore(false)
  }

  function restore(broadcastLogin = true): Promise<void> {
    if (pending) return pending
    const version = generation
    const isCurrent = () => !disposed && generation === version
    busy.value = true
    error.value = ''
    pending = serialize(async () => {
      if (!isCurrent()) return
      const response = await post('refresh')
      if (!isCurrent()) return
      if (response.status === 401) {
        const wasLoggedIn = info.value !== null
        clear()
        if (wasLoggedIn) notice.value = '로그인이 만료되었습니다. 다시 로그인해 주세요.'
        return
      }
      if (!response.ok)
        throw new Error('로그인 상태를 확인하지 못했습니다. 잠시 후 다시 시도해 주세요.')
      const body = await response.json()
      if (!isCurrent()) return
      if (typeof body.data?.accessToken !== 'string')
        throw new Error('인증 응답을 확인할 수 없습니다.')
      const nextInfo = readInfo(body.data.accessToken)
      if (nextInfo.expiresAt <= Date.now()) throw new Error('로그인이 만료되었습니다.')
      const profileResponse = await fetch(`${new URL(baseUrl).origin}/api/v1/users/me`, {
        headers: { Authorization: `Bearer ${body.data.accessToken}` },
        credentials: 'omit',
        cache: 'no-store',
        signal: AbortSignal.timeout(12000),
      })
      if (!profileResponse.ok)
        throw new Error('본인 정보를 불러오지 못했습니다. 다시 로그인해 주세요.')
      const profile = (await profileResponse.json()).data
      if (
        String(profile?.memberId) !== nextInfo.memberId ||
        typeof profile?.name !== 'string' ||
        typeof profile?.email !== 'string' ||
        typeof profile?.role !== 'string'
      )
        throw new Error('본인 정보 응답을 확인할 수 없습니다.')
      if (!isCurrent()) return
      const changedLogin = !info.value || info.value.memberId !== nextInfo.memberId
      accessToken = body.data.accessToken
      info.value = { ...nextInfo, name: profile.name, email: profile.email, roles: [profile.role] }
      notice.value = ''
      schedule()
      if (broadcastLogin && changedLogin) channel?.postMessage('login')
    })
      .catch((cause: unknown) => {
        if (!isCurrent()) return
        clear()
        error.value = cause instanceof Error ? cause.message : '인증 서버에 연결하지 못했습니다.'
      })
      .finally(() => {
        if (isCurrent()) initialized.value = true
        busy.value = false
        pending = undefined
      })
    return pending
  }

  function login() {
    try {
      window.location.assign(endpoint('sso/login'))
    } catch {
      error.value = 'VITE_AUTH_BASE_URL에 HTTPS 인증 서버 주소를 설정해 주세요.'
    }
  }

  async function logout() {
    if (busy.value) return
    busy.value = true
    error.value = ''
    clearTimeout(timer)
    try {
      await serialize(async () => {
        const response = await post('logout')
        if (response.status !== 204) throw new Error('로그아웃하지 못했습니다. 다시 시도해 주세요.')
        generation++
        clear()
        initialized.value = true
        channel?.postMessage('logout')
        notice.value = '안전하게 로그아웃했습니다.'
      })
    } catch {
      error.value = '로그아웃하지 못했습니다. 연결을 확인하고 다시 시도해 주세요.'
      schedule()
    } finally {
      busy.value = false
    }
  }

  return {
    info,
    busy,
    error,
    notice,
    initialized,
    restore,
    ensure: async () => {
      if (pending) await pending
      if (!initialized.value || (info.value && info.value.expiresAt <= Date.now() + 30000)) {
        await restore()
      }
    },
    invalidate: () => {
      generation++
      clear()
      initialized.value = true
      notice.value = '로그인 상태가 변경되었습니다. 다시 로그인해 주세요.'
      channel?.postMessage('logout')
    },
    login,
    logout,
    getAccessToken: () => accessToken,
    dispose: () => {
      disposed = true
      generation++
      clear()
      channel?.close()
    },
  }
}
