import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createSession } from '@/auth/session'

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
const token = () =>
  `header.${btoa(JSON.stringify({ sub: '42', roles: ['DEVELOPER'], exp: Math.floor(Date.now() / 1000) + 900 }))}.signature`
const success = () =>
  new Response(JSON.stringify({ data: { accessToken: token() } }), { status: 200 })
const profile = (memberId = 42) =>
  new Response(
    JSON.stringify({
      data: { memberId, name: '테스트 사용자', email: 'test@example.invalid', role: 'DEVELOPER' },
    }),
  )
function session() {
  const value = createSession('https://localhost:8082')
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
    expect(value.error.value).not.toBe('')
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
        await vi.waitFor(() => expect(value.notice.value).toContain('다른 탭'))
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
    fetchMock.mockImplementation((url) =>
      Promise.resolve(String(url).endsWith('/me') ? profile() : success()),
    )
    await first.restore()
    await vi.waitFor(() => expect(second.info.value?.memberId).toBe('42'))
    await second.ensure()
    expect(second.getAccessToken()).toBeTruthy()
    expect(fetchMock).toHaveBeenCalledTimes(6)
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
