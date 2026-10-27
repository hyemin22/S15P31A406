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

  it('로그인하지 않았으면 포털 로그인으로 보내고 화면을 열지 않는다', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(new Response(null, { status: 401 }))
    const navigate = vi.fn<(url: string) => void>()
    const target = createSession(
      'https://auth.example.invalid',
      'https://portal.example.invalid/',
      navigate,
    )
    await expect(target.accessToken()).rejects.toBeInstanceOf(LoginRequiredError)
    expect(await checkAccess(target, home)).toBe(false)
    expect(navigate).toHaveBeenCalledWith('https://portal.example.invalid/login')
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
