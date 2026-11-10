import { afterEach, describe, expect, it, vi } from 'vitest'
import { createSession, LoginRequiredError } from '@/auth/session'
import { checkAccess } from '@/auth/guard'

const session = vi.hoisted(() => ({
  loginRequired: true,
  accessToken: vi.fn<() => Promise<string>>(),
  isAdmin: vi.fn<() => boolean>(),
  portalHome: vi.fn<() => string>(),
  redirectToLogin: vi.fn<() => void>(),
}))
vi.mock('@/auth/session', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/auth/session')>()),
  getSession: () => session,
}))

const { request } = await import('@/api/client')

afterEach(() => {
  vi.restoreAllMocks()
  session.accessToken.mockReset()
  session.redirectToLogin.mockReset()
})

const home = { name: 'service-list' }

function jwt(expiresAt: number, roles: string[] = ['ADMIN']) {
  const payload = btoa(JSON.stringify({ sub: '1', roles, exp: Math.floor(expiresAt / 1000) }))
  return `header.${payload.replace(/=+$/, '')}.signature`
}

describe('로그인 확인', () => {
  it('인증 서버의 중앙 세션으로 토큰을 받고 만료 전까지 다시 부르지 않는다', async () => {
    const token = jwt(Date.now() + 900_000)
    const fetch = vi
      .spyOn(globalThis, 'fetch')
      .mockResolvedValue(Response.json({ data: { accessToken: token } }))
    const target = createSession('https://auth.example.invalid', 'https://portal.example.invalid')
    expect(target.loginRequired).toBe(true)
    expect(await Promise.all([target.accessToken(), target.accessToken()])).toEqual([token, token])
    expect(await target.accessToken()).toBe(token)
    expect(fetch).toHaveBeenCalledTimes(1)
    expect(fetch).toHaveBeenCalledWith(
      'https://auth.example.invalid/api/v1/auth/browser-token',
      expect.objectContaining({ method: 'POST', credentials: 'include' }),
    )
  })

  it('인증 서버의 5분 토큰은 만료 30초 전까지 그대로 쓰고 그 뒤에 다시 받는다', async () => {
    vi.useFakeTimers({ now: 1_000_000, toFake: ['Date'] })
    try {
      const first = jwt(Date.now() + 300_000)
      const second = jwt(Date.now() + 600_000)
      const fetch = vi
        .spyOn(globalThis, 'fetch')
        .mockResolvedValueOnce(Response.json({ data: { accessToken: first } }))
        .mockResolvedValueOnce(Response.json({ data: { accessToken: second } }))
      const target = createSession('https://auth.example.invalid', 'https://portal.example.invalid')
      expect(await target.accessToken()).toBe(first)
      vi.setSystemTime(1_000_000 + 269_000)
      expect(await target.accessToken()).toBe(first)
      expect(fetch).toHaveBeenCalledTimes(1)
      vi.setSystemTime(1_000_000 + 271_000)
      expect(await target.accessToken()).toBe(second)
      expect(fetch).toHaveBeenCalledTimes(2)
    } finally {
      vi.useRealTimers()
    }
  })

  it('로그인하지 않았으면 포털 로그인으로 보내고 화면을 열지 않는다', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 401 }))
    const navigate = vi.fn<(url: string) => void>()
    const target = createSession(
      'https://auth.example.invalid',
      'https://portal.example.invalid/',
      navigate,
      () => 'https://admin.example.invalid/services',
    )
    await expect(target.accessToken()).rejects.toBeInstanceOf(LoginRequiredError)
    expect(await checkAccess(target, { ...home, fullPath: '/services/12?tab=errors' })).toBe(false)
    // 로그인한 뒤 열려던 화면으로 돌아오도록 그 주소를 continue로 넘깁니다(S15P31A406-431).
    expect(navigate).toHaveBeenCalledWith(
      'https://portal.example.invalid/login?continue=' +
        encodeURIComponent('https://admin.example.invalid/services/12?tab=errors'),
    )
  })

  it('돌아올 주소를 주지 않으면 지금 주소를, null이면 아무 주소도 넘기지 않는다', () => {
    const navigate = vi.fn<(url: string) => void>()
    const target = createSession(
      'https://auth.example.invalid',
      'https://portal.example.invalid',
      navigate,
      () => 'https://admin.example.invalid/notifications?page=2',
    )
    target.redirectToLogin()
    expect(navigate).toHaveBeenLastCalledWith(
      'https://portal.example.invalid/login?continue=' +
        encodeURIComponent('https://admin.example.invalid/notifications?page=2'),
    )
    target.redirectToLogin(null)
    expect(navigate).toHaveBeenLastCalledWith('https://portal.example.invalid/login')
  })

  it('인증 서버에 닿지 않아도 화면을 열지 않는다', async () => {
    vi.spyOn(globalThis, 'fetch').mockRejectedValue(new TypeError('network'))
    const navigate = vi.fn<(url: string) => void>()
    const target = createSession(
      'https://auth.example.invalid',
      'https://portal.example.invalid',
      navigate,
    )
    expect(await checkAccess(target, home)).toBe(false)
    expect(navigate).toHaveBeenCalledOnce()
  })

  it('인증 서버 주소가 없으면(로컬 개발 서버) 로그인을 확인하지 않는다', async () => {
    const fetch = vi.spyOn(globalThis, 'fetch')
    expect(await checkAccess(createSession('', ''), home)).toBe(true)
    expect(fetch).not.toHaveBeenCalled()
  })
})

describe('다른 앱에서 로그아웃(S15P31A406-431)', () => {
  afterEach(() => vi.useRealTimers())

  function watched(fetch: ReturnType<typeof vi.spyOn>) {
    const navigate = vi.fn<(url: string) => void>()
    const target = createSession(
      'https://auth.example.invalid',
      'https://portal.example.invalid',
      navigate,
      () => 'https://admin.example.invalid/services/3',
    )
    return { target, navigate, fetch, stop: target.watchLogout() }
  }

  it('탭이 다시 보일 때 세션이 끝났으면 토큰이 남아 있어도 로그인으로 보낸다', async () => {
    vi.useFakeTimers({ now: 1_000_000, toFake: ['Date'] })
    const fetch = vi
      .spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(Response.json({ data: { accessToken: jwt(Date.now() + 900_000) } }))
      .mockResolvedValue(new Response(null, { status: 401 }))
    const { target, navigate, stop } = watched(fetch)
    await target.accessToken()

    // 방금 확인했으면 다시 부르지 않습니다.
    window.dispatchEvent(new Event('focus'))
    expect(fetch).toHaveBeenCalledTimes(1)

    vi.setSystemTime(Date.now() + 31_000)
    window.dispatchEvent(new Event('focus'))
    await vi.waitFor(() => expect(navigate).toHaveBeenCalledOnce())
    expect(fetch).toHaveBeenCalledTimes(2)
    expect(navigate).toHaveBeenCalledWith(
      'https://portal.example.invalid/login?continue=' +
        encodeURIComponent('https://admin.example.invalid/services/3'),
    )
    stop()
  })

  it('세션이 남아 있거나 인증 서버에 닿지 않으면 화면을 그대로 둔다', async () => {
    vi.useFakeTimers({ now: 1_000_000, toFake: ['Date'] })
    const fetch = vi
      .spyOn(globalThis, 'fetch')
      .mockResolvedValueOnce(Response.json({ data: { accessToken: jwt(Date.now() + 900_000) } }))
      .mockResolvedValueOnce(Response.json({ data: { accessToken: jwt(Date.now() + 900_000) } }))
      .mockRejectedValue(new TypeError('network'))
    const { target, navigate, stop } = watched(fetch)
    await target.accessToken()

    vi.setSystemTime(Date.now() + 31_000)
    document.dispatchEvent(new Event('visibilitychange'))
    await vi.waitFor(() => expect(fetch).toHaveBeenCalledTimes(2))
    // 다시 받은 토큰 처리가 끝날 때까지 기다립니다.
    await new Promise((resolve) => setTimeout(resolve, 0))
    vi.setSystemTime(Date.now() + 31_000)
    window.dispatchEvent(new Event('focus'))
    await vi.waitFor(() => expect(fetch).toHaveBeenCalledTimes(3))
    await new Promise((resolve) => setTimeout(resolve, 0))
    expect(navigate).not.toHaveBeenCalled()

    stop()
    vi.setSystemTime(Date.now() + 31_000)
    window.dispatchEvent(new Event('focus'))
    expect(fetch).toHaveBeenCalledTimes(3)
  })
})

describe('관리자 확인', () => {
  function sessionWith(roles: string[]) {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(
      Response.json({ data: { accessToken: jwt(Date.now() + 900_000, roles) } }),
    )
    return createSession('https://auth.example.invalid', 'https://portal.example.invalid')
  }

  it('토큰의 역할에 ADMIN이 있으면 화면을 연다', async () => {
    expect(await checkAccess(sessionWith(['ADMIN']), home)).toBe(true)
  })

  it.each([[['DEVELOPER']], [['REVIEWER']], [[]]])(
    '역할이 %j이면 권한 없음 화면으로 보낸다',
    async (roles) => {
      const target = sessionWith(roles)
      expect(await checkAccess(target, home)).toEqual({ name: 'forbidden' })
      expect(await checkAccess(target, { name: 'forbidden' })).toBe(true)
    },
  )

  it('관리자가 권한 없음 화면으로 오면 첫 화면으로 보낸다', async () => {
    expect(await checkAccess(sessionWith(['ADMIN']), { name: 'forbidden' })).toBe('/')
  })

  it('권한 없음 화면의 버튼은 배포 포털 첫 화면으로 간다', () => {
    const target = createSession('https://auth.example.invalid', 'https://portal.example.invalid/x')
    expect(target.portalHome()).toBe('https://portal.example.invalid/')
  })
})

describe('API 요청의 로그인', () => {
  it('액세스 토큰을 Authorization 헤더로 붙인다', async () => {
    session.accessToken.mockResolvedValue('access-token')
    const fetch = vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json({ ok: true }))
    await request('/api/v1/services')
    expect(fetch.mock.calls[0]?.[1]?.headers).toMatchObject({
      Authorization: 'Bearer access-token',
    })
  })

  it('로그인하지 않았거나 API가 401이면 로그인으로 보낸다', async () => {
    session.accessToken.mockRejectedValue(new LoginRequiredError())
    const fetch = vi.spyOn(globalThis, 'fetch')
    await expect(request('/api/v1/services')).rejects.toMatchObject({ status: 401 })
    expect(fetch).not.toHaveBeenCalled()
    expect(session.redirectToLogin).toHaveBeenCalledOnce()

    session.accessToken.mockResolvedValue('expired-token')
    fetch.mockResolvedValue(new Response(null, { status: 401 }))
    await expect(request('/api/v1/services')).rejects.toMatchObject({ status: 401 })
    expect(session.redirectToLogin).toHaveBeenCalledTimes(2)
  })
})
