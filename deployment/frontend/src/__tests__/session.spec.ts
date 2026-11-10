import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createSession } from '@/auth/session'
import { beginPageOnboarding, readOnboardingStatus } from '@/lib/onboarding'

const sessions: ReturnType<typeof createSession>[] = []
const fetchMock = vi.fn<typeof fetch>()
const channels = new Set<TestBroadcastChannel>()
const messages: unknown[] = []
class TestBroadcastChannel extends EventTarget {
  constructor(readonly name: string) {
    super()
    channels.add(this)
  }
  postMessage(data: unknown) {
    messages.push(data)
    for (const peer of channels) {
      if (peer !== this && peer.name === this.name) {
        queueMicrotask(() => peer.dispatchEvent(new MessageEvent('message', { data })))
      }
    }
  }
  close() {
    channels.delete(this)
  }
}
function deferredResponse() {
  let resolve!: (response: Response) => void
  const promise = new Promise<Response>((done) => {
    resolve = done
  })
  return { promise, resolve }
}
const token = (lifetimeSeconds = 900) =>
  `header.${btoa(JSON.stringify({ sub: '42', roles: ['DEVELOPER'], exp: Math.floor(Date.now() / 1000) + lifetimeSeconds }))}.signature`
const success = (lifetimeSeconds?: number) =>
  new Response(JSON.stringify({ data: { accessToken: token(lifetimeSeconds) } }), { status: 200 })
const profile = (memberId = 42) =>
  new Response(
    JSON.stringify({
      data: { memberId, name: '테스트 사용자', email: 'test@example.invalid', role: 'DEVELOPER' },
    }),
  )
function session(baseUrl = 'https://localhost:8082') {
  const value = createSession(baseUrl)
  sessions.push(value)
  return value
}

beforeEach(() => {
  vi.useFakeTimers()
  fetchMock.mockReset()
  vi.stubGlobal('fetch', fetchMock)
  vi.stubGlobal('BroadcastChannel', TestBroadcastChannel)
  messages.length = 0
  Object.defineProperty(navigator, 'locks', {
    configurable: true,
    value: {
      request: vi.fn<(name: string, action: () => Promise<void>) => Promise<void>>(
        (_name, action) => action(),
      ),
    },
  })
  localStorage.clear()
  sessionStorage.clear()
})

afterEach(() => {
  sessions.splice(0).forEach((value) => value.dispose())
  channels.clear()
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('SSO session', () => {
  it('앱에서 먼저 가입해 콜백 쿼리가 없어도 인증 복원의 신규 신호로 안내를 등록한다', async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            data: { accessToken: token(), newMemberId: 42 },
          }),
          { status: 200 },
        ),
      )
      .mockResolvedValueOnce(profile())
    const value = session()
    await value.restore()
    expect(value.info.value?.memberId).toBe('42')
    expect(localStorage.getItem('gscode:onboarding:42:registered')).toBe('1')
    expect(readOnboardingStatus('42')).toBe('pending')
    expect(await beginPageOnboarding('42', 'app-store')).toBe(true)
    expect(await beginPageOnboarding('42', 'app-store')).toBe(false)
  })

  it('본인과 다른 신규 회원 신호나 검증되지 않은 프로필로 안내를 등록하지 않는다', async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            data: { accessToken: token(), newMemberId: 99 },
          }),
          { status: 200 },
        ),
      )
      .mockResolvedValueOnce(profile())
    const value = session()
    await value.restore()
    expect(localStorage.length).toBe(0)
    fetchMock
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            data: { accessToken: token(), newMemberId: 42 },
          }),
          { status: 200 },
        ),
      )
      .mockResolvedValueOnce(profile(99))
    await value.restore()
    expect(value.info.value).toBeNull()
    expect(localStorage.length).toBe(0)
  })

  it.each([
    '',
    'not-a-url',
    'http://localhost:8082',
    'https://user:password@example.invalid',
    'https://example.invalid?token=test',
    'https://example.invalid#fragment',
  ])('인증 주소가 잘못되면 원시 URL 오류 대신 안내하고 요청하지 않는다: %s', async (baseUrl) => {
    const value = session(baseUrl)
    await value.restore()
    expect(value.error.value).toBe(
      '인증 서버 연결 설정이 올바르지 않습니다. 관리자에게 문의해 주세요.',
    )
    expect(value.info.value).toBeNull()
    expect(value.initialized.value).toBe(true)
    expect(value.busy.value).toBe(false)
    expect(fetchMock).not.toHaveBeenCalled()
    value.login()
    expect(value.error.value).toBe(
      '인증 서버 연결 설정이 올바르지 않습니다. 관리자에게 문의해 주세요.',
    )
  })

  it('동시 복원을 한 번만 요청하고 토큰을 메모리에만 둔다', async () => {
    fetchMock.mockResolvedValueOnce(success()).mockResolvedValueOnce(profile())
    const value = session()
    await Promise.all([value.restore(), value.restore()])
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(value.info.value?.memberId).toBe('42')
    expect(value.info.value?.roles).toEqual(['DEVELOPER'])
    expect(value.info.value?.name).toBe('테스트 사용자')
    expect(value.info.value?.email).toBe('test@example.invalid')
    expect(fetchMock.mock.calls[1]?.[1]).toMatchObject({
      credentials: 'omit',
      headers: { Authorization: expect.stringMatching(/^Bearer /) },
    })
    expect(value.getAccessToken()).toBeTruthy()
    expect(localStorage.length).toBe(0)
    expect(sessionStorage.length).toBe(0)
    expect(fetchMock.mock.calls[0]?.[1]).toMatchObject({
      credentials: 'include',
      headers: { 'X-CSRF-Protection': '1' },
    })
  })

  it('로그인 쿠키가 없으면 자동 재시도 없이 로그인 화면으로 돌아간다', async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 401 }))
    const value = session()
    await value.restore()
    await vi.advanceTimersByTimeAsync(900000)
    expect(value.info.value).toBeNull()
    expect(value.error.value).toBe('')
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('만료 전에 자동 갱신하고 성공한 로그아웃 후 갱신을 멈춘다', async () => {
    fetchMock.mockImplementation((url) =>
      Promise.resolve(String(url).endsWith('/me') ? profile() : success()),
    )
    const value = session()
    await value.restore()
    await vi.advanceTimersByTimeAsync(870000)
    expect(fetchMock).toHaveBeenCalledTimes(4)
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }))
    await value.logout()
    expect(value.info.value).toBeNull()
    expect(value.getAccessToken()).toBeNull()
    await vi.advanceTimersByTimeAsync(900000)
    expect(fetchMock).toHaveBeenCalledTimes(5)
  })

  it('인증 서버의 5분 토큰도 만료 30초 전에만 갱신한다', async () => {
    fetchMock.mockImplementation((url) =>
      Promise.resolve(String(url).endsWith('/me') ? profile() : success(300)),
    )
    const value = session()
    await value.restore()
    expect(fetchMock).toHaveBeenCalledTimes(2)
    // 4분 29초까지는 다시 부르지 않고, 4분 30초에 토큰과 프로필을 한 번씩 다시 받는다
    await vi.advanceTimersByTimeAsync(269000)
    expect(fetchMock).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1000)
    expect(fetchMock).toHaveBeenCalledTimes(4)
    // 이어서 받은 토큰도 같은 간격으로 갱신한다(9분 동안 2번)
    await vi.advanceTimersByTimeAsync(270000)
    expect(fetchMock).toHaveBeenCalledTimes(6)
    expect(value.getAccessToken()).toBeTruthy()
  })

  it('창 포커스로 시작된 재확인 중에 눌러도 한 번에 로그아웃한다', async () => {
    fetchMock.mockResolvedValueOnce(success()).mockResolvedValueOnce(profile())
    const value = session()
    await value.restore()
    const refresh = deferredResponse()
    fetchMock
      .mockReturnValueOnce(refresh.promise)
      .mockResolvedValueOnce(profile())
      .mockResolvedValueOnce(new Response(null, { status: 204 }))
    const restoring = value.restore()
    expect(value.busy.value).toBe(true)
    const loggingOut = value.logout()
    expect(value.loggingOut.value).toBe(true)
    refresh.resolve(success())
    await restoring
    await loggingOut
    expect(value.info.value).toBeNull()
    expect(value.notice.value).toContain('안전하게 로그아웃')
    expect(value.loggingOut.value).toBe(false)
    expect(String(fetchMock.mock.calls[fetchMock.mock.calls.length - 1]?.[0])).toContain(
      '/api/v1/auth/logout',
    )
  })

  it('로그아웃 저장소 오류를 성공으로 표시하지 않는다', async () => {
    fetchMock
      .mockResolvedValueOnce(success())
      .mockResolvedValueOnce(profile())
      .mockResolvedValueOnce(new Response(null, { status: 503 }))
    const value = session()
    await value.restore()
    await value.logout()
    expect(value.info.value?.memberId).toBe('42')
    expect(value.error.value).toContain('로그아웃하지 못했습니다')
    expect(value.notice.value).not.toContain('안전하게 로그아웃')
  })

  it('갱신 중 네트워크 오류는 재시도하지 않고 메모리 인증 상태를 지운다', async () => {
    fetchMock
      .mockResolvedValueOnce(success())
      .mockResolvedValueOnce(profile())
      .mockRejectedValueOnce(new TypeError('Failed to fetch'))
    const value = session()
    await value.restore()
    await value.restore()
    expect(value.info.value).toBeNull()
    expect(value.error.value).toBe('인증 서버에 연결하지 못했습니다. 잠시 후 다시 시도해 주세요.')
    await vi.advanceTimersByTimeAsync(900000)
    expect(fetchMock).toHaveBeenCalledTimes(3)
  })

  it('다른 회원 정보가 반환되면 화면에 표시하지 않는다', async () => {
    fetchMock.mockResolvedValueOnce(success()).mockResolvedValueOnce(profile(99))
    const value = session()
    await value.restore()
    expect(value.info.value).toBeNull()
    expect(value.getAccessToken()).toBeNull()
    expect(value.error.value).toContain('본인 정보')
  })

  it('본인 정보 조회 실패를 로그인 성공으로 표시하지 않는다', async () => {
    fetchMock
      .mockResolvedValueOnce(success())
      .mockResolvedValueOnce(new Response(null, { status: 503 }))
    const value = session()
    await value.restore()
    expect(value.info.value).toBeNull()
    expect(value.error.value).toContain('본인 정보')
  })
  it.each(['invalidate', 'logout'] as const)(
    '%s 뒤 도착한 본인 정보가 로그인 상태를 되살리지 않는다',
    async (action) => {
      const delayed = deferredResponse()
      fetchMock.mockResolvedValueOnce(success()).mockReturnValueOnce(delayed.promise)
      const value = session()
      const pending = value.restore()
      await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2))
      if (action === 'invalidate') value.invalidate()
      else {
        const peer = new TestBroadcastChannel('gscode-auth')
        peer.postMessage('logout')
        peer.close()
      }
      delayed.resolve(profile())
      await pending
      expect(value.info.value).toBeNull()
      expect(value.getAccessToken()).toBeNull()
      expect(value.notice.value).not.toBe('')
      await vi.advanceTimersByTimeAsync(900000)
      expect(fetchMock).toHaveBeenCalledTimes(2)
    },
  )

  it('무효화한 갱신의 늦은 오류가 로그아웃 안내를 덮어쓰지 않는다', async () => {
    const delayed = deferredResponse()
    fetchMock.mockResolvedValueOnce(success()).mockReturnValueOnce(delayed.promise)
    const value = session()
    const pending = value.restore()
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2))
    value.invalidate()
    delayed.resolve(new Response(null, { status: 503 }))
    await pending
    expect(value.info.value).toBeNull()
    expect(value.error.value).toBe('')
    expect(value.notice.value).toContain('로그인 상태가 변경')
  })

  it('다른 탭의 로그인 성공으로 기존 미로그인 탭도 쿠키를 다시 확인하고 알림은 재전파하지 않는다', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 401 }))
    const first = session()
    const second = session()
    await first.ensure()
    await second.ensure()
    messages.length = 0
    fetchMock.mockImplementation((url) =>
      Promise.resolve(String(url).endsWith('/me') ? profile() : success()),
    )
    await first.restore()
    await vi.waitFor(() => expect(second.info.value?.memberId).toBe('42'))
    await second.ensure()
    expect(second.getAccessToken()).toBeTruthy()
    expect(fetchMock).toHaveBeenCalledTimes(5)
    expect(messages).toEqual(['login'])
    expect(localStorage.length).toBe(0)
    expect(sessionStorage.length).toBe(0)
  })

  it('진행 중 갱신이 있어도 로그인 알림 이후 최신 쿠키로 다시 복원한다', async () => {
    const delayed = deferredResponse()
    fetchMock
      .mockResolvedValueOnce(success())
      .mockReturnValueOnce(delayed.promise)
      .mockResolvedValueOnce(success())
      .mockResolvedValueOnce(profile())
    const value = session()
    const pending = value.restore()
    await vi.waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2))
    const peer = new TestBroadcastChannel('gscode-auth')
    peer.postMessage('login')
    await Promise.resolve()
    delayed.resolve(profile(99))
    await pending
    await vi.waitFor(() => expect(value.info.value?.memberId).toBe('42'))
    expect(fetchMock).toHaveBeenCalledTimes(4)
    expect(messages).toEqual(['login'])
    peer.close()
  })
})

describe('탭 간 인증 경합', () => {
  class TestChannel {
    static peers = new Set<TestChannel>()
    static sent: unknown[] = []
    private listener?: (event: { data: unknown }) => void
    constructor(_name: string) {
      TestChannel.peers.add(this)
    }
    addEventListener(_type: string, listener: (event: { data: unknown }) => void) {
      this.listener = listener
    }
    postMessage(data: unknown) {
      TestChannel.sent.push(data)
      for (const peer of TestChannel.peers) if (peer !== this) peer.listener?.({ data })
    }
    close() {
      TestChannel.peers.delete(this)
    }
  }

  beforeEach(() => {
    TestChannel.peers.clear()
    TestChannel.sent = []
    vi.stubGlobal('BroadcastChannel', TestChannel)
  })

  it('다른 탭의 로그아웃 뒤 도착한 토큰 응답이 인증 상태를 되살리지 않는다', async () => {
    let respond!: (response: Response) => void
    fetchMock.mockImplementationOnce(
      () =>
        new Promise<Response>((resolve) => {
          respond = resolve
        }),
    )
    const first = session()
    const second = session()
    const pending = first.restore()
    second.invalidate()
    respond(success())
    await pending
    expect(first.getAccessToken()).toBeNull()
    expect(first.info.value).toBeNull()
    expect(first.notice.value).toContain('다른 탭')
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it('로그인 알림은 다른 탭이 서버에서 상태를 복원하게 하며 토큰을 공유하지 않는다', async () => {
    fetchMock.mockImplementation((url) =>
      Promise.resolve(String(url).endsWith('/me') ? profile() : success()),
    )
    const first = session()
    const second = session()
    await first.restore()
    await vi.advanceTimersByTimeAsync(0)
    expect(second.info.value?.memberId).toBe('42')
    expect(fetchMock).toHaveBeenCalledTimes(4)
    expect(TestChannel.sent).toEqual(['login'])
    expect(localStorage.length).toBe(0)
    expect(sessionStorage.length).toBe(0)
    expect(fetchMock.mock.calls[0]?.[0]).toBe('https://localhost:8082/api/v1/auth/browser-token')
  })

  it('회원 정보 응답이 늦게 도착해도 로그아웃 후 상태를 복원하지 않는다', async () => {
    let respond!: (response: Response) => void
    fetchMock.mockResolvedValueOnce(success())
    fetchMock.mockImplementationOnce(
      () =>
        new Promise<Response>((resolve) => {
          respond = resolve
        }),
    )
    const first = session()
    const second = session()
    const pending = first.restore()
    await vi.advanceTimersByTimeAsync(0)
    second.invalidate()
    respond(profile())
    await pending
    expect(first.info.value).toBeNull()
    expect(first.getAccessToken()).toBeNull()
  })

  it('새 탭에서 만료를 확인해도 이미 열린 탭의 인증 상태를 지운다', async () => {
    fetchMock.mockResolvedValueOnce(success()).mockResolvedValueOnce(profile())
    const first = session()
    await first.restore()
    const second = session()
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 401 }))
    await second.restore()
    expect(first.getAccessToken()).toBeNull()
    expect(first.info.value).toBeNull()
    expect(TestChannel.sent).toContain('logout')
  })

  it('만료된 탭으로 돌아오면 서버 세션을 다시 확인한다', async () => {
    fetchMock.mockImplementation((url) =>
      Promise.resolve(String(url).endsWith('/me') ? profile() : success()),
    )
    const value = session()
    await value.restore()
    await vi.advanceTimersByTimeAsync(31000)
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 401 }))
    window.dispatchEvent(new Event('focus'))
    await vi.advanceTimersByTimeAsync(0)
    expect(value.info.value).toBeNull()
    expect(TestChannel.sent).toContain('logout')
  })
  it('로그인 알림을 확인하는 동안 화면 정보는 유지하고 API는 새 인증 복원을 기다린다', async () => {
    fetchMock.mockResolvedValueOnce(success()).mockResolvedValueOnce(profile())
    const value = session()
    await value.restore()
    const delayed = deferredResponse()
    fetchMock.mockReturnValueOnce(delayed.promise).mockResolvedValueOnce(profile())
    const peer = new TestChannel('gscode-auth')
    peer.postMessage('login')
    await vi.advanceTimersByTimeAsync(0)
    expect(value.info.value?.memberId).toBe('42')
    expect(value.getAccessToken()).toBeNull()
    let completed = false
    const checking = value.ensure().then(() => {
      completed = true
    })
    await vi.advanceTimersByTimeAsync(0)
    expect(completed).toBe(false)
    delayed.resolve(success())
    await checking
    expect(value.info.value?.memberId).toBe('42')
    expect(value.getAccessToken()).toBeTruthy()
    expect(fetchMock).toHaveBeenCalledTimes(4)
    peer.close()
  })

  it('로그인 재확인 중 다른 탭에서 로그아웃하면 늦은 응답을 버린다', async () => {
    fetchMock.mockResolvedValueOnce(success()).mockResolvedValueOnce(profile())
    const value = session()
    await value.restore()
    const delayed = deferredResponse()
    fetchMock.mockReturnValueOnce(delayed.promise)
    const peer = new TestChannel('gscode-auth')
    peer.postMessage('login')
    await vi.advanceTimersByTimeAsync(0)
    peer.postMessage('logout')
    delayed.resolve(success())
    await value.ensure()
    expect(value.info.value).toBeNull()
    expect(value.getAccessToken()).toBeNull()
    expect(value.notice.value).toContain('다른 탭')
    expect(fetchMock).toHaveBeenCalledTimes(3)
    peer.close()
  })
})
