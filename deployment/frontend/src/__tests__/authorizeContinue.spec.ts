import { afterEach, describe, expect, it, vi } from 'vitest'
import { createSession } from '@/auth/session'
import { checkAccess } from '@/auth/guard'
import {
  authorizeContinueUrl,
  rememberAuthorizeContinue,
  takeAuthorizeContinue,
} from '@/auth/authorizeContinue'

const AUTH = 'https://auth.gscode.localhost'
const AUTHORIZE = `${AUTH}/oauth2/authorize?response_type=code&client_id=mcp-1&state=s`

function loggedIn(session: ReturnType<typeof createSession>) {
  session.initialized.value = true
  session.info.value = {
    employeeNo: null,
    department: null,
    memberId: '1',
    name: '테스트',
    email: 'test@example.invalid',
    roles: ['DEVELOPER'],
    expiresAt: Date.now() + 900000,
  }
}

afterEach(() => sessionStorage.clear())

describe('AI 도구 연결 중 로그인 뒤 돌아갈 주소', () => {
  it('인증 서버의 인가 엔드포인트만 받는다', () => {
    expect(authorizeContinueUrl(AUTHORIZE, AUTH)).toBe(AUTHORIZE)
    expect(authorizeContinueUrl('https://localhost:8082/oauth2/authorize', AUTH)).toBeNull()
    expect(authorizeContinueUrl('https://attacker.example/oauth2/authorize', AUTH)).toBeNull()
    expect(authorizeContinueUrl(`${AUTH}/api/v1/auth/logout`, AUTH)).toBeNull()
    expect(authorizeContinueUrl(`https://user:pw@localhost:8082/oauth2/authorize`, AUTH)).toBeNull()
    expect(authorizeContinueUrl('/oauth2/authorize', AUTH)).toBeNull()
    expect(authorizeContinueUrl(['x'], AUTH)).toBeNull()
  })

  it('한 번만 꺼낼 수 있고 10분이 지나면 버린다', () => {
    rememberAuthorizeContinue(AUTHORIZE, 1000)
    expect(takeAuthorizeContinue(AUTH, 2000)).toBe(AUTHORIZE)
    expect(takeAuthorizeContinue(AUTH, 2000)).toBeNull()

    rememberAuthorizeContinue(AUTHORIZE, 0)
    expect(takeAuthorizeContinue(AUTH, 10 * 60 * 1000 + 1)).toBeNull()
  })

  it('로그인 화면에서 기억했다가 로그인을 마치면 앱 스토어 대신 인가 주소로 돌아간다', async () => {
    const session = createSession(AUTH)
    session.initialized.value = true
    const navigate = vi.fn<(url: string) => void>()

    expect(
      await checkAccess(
        session,
        { name: 'auth', meta: {}, query: { continue: AUTHORIZE } },
        AUTH,
        navigate,
      ),
    ).toBe(true)
    expect(navigate).not.toHaveBeenCalled()

    loggedIn(session)
    expect(await checkAccess(session, { name: 'auth-callback', meta: {} }, AUTH, navigate)).toBe(
      false,
    )
    expect(navigate).toHaveBeenCalledWith(AUTHORIZE)

    // 한 번 돌아간 뒤에는 평소처럼 앱 스토어로 갑니다.
    expect(await checkAccess(session, { name: 'auth', meta: {} }, AUTH, navigate)).toEqual({
      name: 'app-store',
      replace: true,
    })
    session.dispose()
  })

  it('다른 주소는 기억하지 않는다', async () => {
    const session = createSession(AUTH)
    loggedIn(session)
    const navigate = vi.fn<(url: string) => void>()

    expect(
      await checkAccess(
        session,
        { name: 'auth', meta: {}, query: { continue: 'https://attacker.example/' } },
        AUTH,
        navigate,
      ),
    ).toEqual({ name: 'app-store', replace: true })
    expect(navigate).not.toHaveBeenCalled()
    session.dispose()
  })
})
