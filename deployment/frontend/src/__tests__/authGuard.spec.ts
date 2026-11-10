import { afterEach, describe, expect, it, vi } from 'vitest'
import { createSession } from '@/auth/session'
import { checkAccess } from '@/auth/guard'
import { clearOnboardingRequest, onboardingRequest, readOnboardingStatus } from '@/lib/onboarding'

afterEach(() => {
  vi.unstubAllEnvs()
  localStorage.clear()
  sessionStorage.clear()
  clearOnboardingRequest()
})

describe('route access', () => {
  it.each([undefined, '2', ['1', '1']])(
    '신규 회원과 일치하지 않는 %s는 기록하지 않는다',
    async (newMember) => {
      const session = createSession('https://localhost:8082')
      session.initialized.value = true
      session.info.value = {
        memberId: '1',
        name: '테스트',
        email: 'test@example.invalid',
        employeeNo: null,
        department: null,
        roles: ['DEVELOPER'],
        expiresAt: Date.now() + 900000,
      }
      expect(
        await checkAccess(session, {
          name: 'auth-callback',
          meta: {},
          query: newMember === undefined ? {} : { newMember },
        }),
      ).toEqual({ name: 'app-store', replace: true })
      expect(readOnboardingStatus('1')).toBeNull()
      session.dispose()
    },
  )

  it('인증한 신규 회원만 기록하고 MCP 복귀를 우선한다', async () => {
    const session = createSession('https://auth.example.invalid')
    session.initialized.value = true
    session.info.value = {
      memberId: '1',
      name: '테스트',
      email: 'test@example.invalid',
      employeeNo: null,
      department: null,
      roles: ['DEVELOPER'],
      expiresAt: Date.now() + 900000,
    }
    const next = 'https://auth.example.invalid/oauth2/authorize?client_id=test'
    await checkAccess(
      session,
      { name: 'auth', meta: {}, query: { continue: next } },
      'https://auth.example.invalid',
      vi.fn<(url: string) => void>(),
    )
    // 콜백 직전에 로그인 복귀 주소가 저장된 상황을 만듭니다.
    sessionStorage.setItem(
      'gscode-authorize-continue',
      JSON.stringify({ url: next, savedAt: Date.now() }),
    )
    const navigate = vi.fn<(url: string) => void>()
    expect(
      await checkAccess(
        session,
        { name: 'auth-callback', meta: {}, query: { newMember: '1' } },
        'https://auth.example.invalid',
        navigate,
      ),
    ).toBe(false)
    expect(navigate).toHaveBeenCalledWith(next)
    expect(readOnboardingStatus('1')).toBe('pending')
    expect(onboardingRequest.value).toBe('1')
    session.dispose()
  })
  // 관리자의 첫 화면은 운영 관리의 앱 관리입니다(S15P31A406-306). 운영 관리는 다른 앱이라 주소로 옮겨 갑니다.
  it('관리자 콜백은 운영 관리 앱 관리로 보내며 일반 계정은 앱 만들기로 보낸다', async () => {
    vi.stubEnv('VITE_OPS_URL', 'https://admin.example.invalid')
    const session = createSession('https://localhost:8082')
    session.initialized.value = true
    session.info.value = {
      employeeNo: null,
      department: null,
      memberId: '1',
      name: '테스트',
      email: 'test@example.invalid',
      roles: ['ADMIN'],
      expiresAt: Date.now() + 900000,
    }
    const ensure = vi.spyOn(session, 'ensure')
    const navigate = vi.fn<(url: string) => void>()
    expect(await checkAccess(session, { name: 'auth-callback', meta: {} }, '', navigate)).toBe(
      false,
    )
    expect(navigate).toHaveBeenCalledWith('https://admin.example.invalid/services')
    session.info.value.roles = ['DEVELOPER']
    expect(await checkAccess(session, { name: 'auth', meta: {} })).toEqual({
      name: 'app-store',
      replace: true,
    })
    expect(ensure).toHaveBeenCalledTimes(2)
    session.dispose()
  })
  it('운영 관리 주소가 없으면 관리자도 앱 스토어로 보낸다', async () => {
    vi.stubEnv('VITE_OPS_URL', '')
    const session = createSession('https://localhost:8082')
    session.initialized.value = true
    session.info.value = {
      employeeNo: null,
      department: null,
      memberId: '1',
      name: '테스트',
      email: 'test@example.invalid',
      roles: ['ADMIN'],
      expiresAt: Date.now() + 900000,
    }
    const navigate = vi.fn<(url: string) => void>()
    expect(await checkAccess(session, { name: 'auth', meta: {} }, '', navigate)).toEqual({
      name: 'app-store',
      replace: true,
    })
    expect(navigate).not.toHaveBeenCalled()
    session.dispose()
  })
  it.each(['approval-list', 'approval-review'])(
    '%s는 로그인한 승인자와 관리자만 접근한다',
    async (name) => {
      const session = createSession('https://localhost:8082')
      session.initialized.value = true
      const target = { name, meta: { requiresAuth: true, reviewOnly: true } }
      expect(await checkAccess(session, target)).toMatchObject({ name: 'auth' })
      session.info.value = {
        employeeNo: null,
        department: null,
        memberId: '1',
        name: '테스트',
        email: 'test@example.invalid',
        roles: ['DEVELOPER'],
        expiresAt: Date.now() + 900000,
      }
      expect(await checkAccess(session, target)).toMatchObject({ name: 'forbidden' })
      for (const role of ['REVIEWER', 'ADMIN']) {
        session.info.value.roles = [role]
        expect(await checkAccess(session, target)).toBe(true)
      }
      session.dispose()
    },
  )
})
