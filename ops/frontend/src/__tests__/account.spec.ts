import { afterEach, describe, expect, it, vi } from 'vitest'
import { loadProfile } from '@/auth/account'

// 본인 정보(인증 서버 USER-01)를 읽는 프로필 불러오기. 로그인을 확인하는 환경으로 둡니다.
vi.mock('@/auth/session', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/auth/session')>()),
  getSession: () => ({
    loginRequired: true,
    accessToken: async () => 'test-access-token',
    redirectToLogin: () => {},
  }),
}))

const AUTH = 'https://auth.example.invalid'

afterEach(() => {
  vi.restoreAllMocks()
})

describe('loadProfile', () => {
  it('본인 정보의 사번을 함께 읽고, 응답에 없으면 null로 둔다', async () => {
    const fetchSpy = vi.spyOn(globalThis, 'fetch')
    fetchSpy.mockResolvedValueOnce(
      Response.json({ data: { name: '홍길동', role: 'ADMIN', employeeNo: 'A12345' } }),
    )
    expect(await loadProfile(AUTH)).toEqual({ name: '홍길동', role: 'ADMIN', employeeNo: 'A12345' })

    fetchSpy.mockResolvedValueOnce(Response.json({ data: { name: '홍길동', role: 'ADMIN' } }))
    expect(await loadProfile(AUTH)).toEqual({ name: '홍길동', role: 'ADMIN', employeeNo: null })
  })
})
