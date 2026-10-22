import { describe, expect, it, vi } from 'vitest'
import { createSession } from '@/auth/session'
import { checkAccess } from '@/auth/guard'

describe('route access', () => {
  it('미인증 관리 페이지는 로그인으로, 일반 사용자는 접근 불가 화면으로 보낸다', async () => {
    const session = createSession('https://localhost:8082')
    session.initialized.value = true
    const target = { name: 'user-management', meta: { requiresAuth: true, adminOnly: true } }
    expect(await checkAccess(session, target)).toMatchObject({ name: 'auth' })
    session.info.value = {
      memberId: '1',
      name: '테스트',
      email: 'test@example.invalid',
      roles: ['DEVELOPER'],
      expiresAt: Date.now() + 900000,
    }
    expect(await checkAccess(session, target)).toMatchObject({ name: 'forbidden' })
    session.info.value.roles = ['ADMIN']
    expect(await checkAccess(session, target)).toBe(true)
    session.dispose()
  })
  it('관리자 콜백은 관리 화면으로 replace하며 일반 계정은 대시보드로 보낸다', async () => {
    const session = createSession('https://localhost:8082')
    session.initialized.value = true
    session.info.value = {
      memberId: '1',
      name: '테스트',
      email: 'test@example.invalid',
      roles: ['ADMIN'],
      expiresAt: Date.now() + 900000,
    }
    const ensure = vi.spyOn(session, 'ensure')
    expect(await checkAccess(session, { name: 'auth-callback', meta: {} })).toEqual({
      name: 'user-management',
      replace: true,
    })
    session.info.value.roles = ['DEVELOPER']
    expect(await checkAccess(session, { name: 'auth', meta: {} })).toEqual({
      name: 'dashboard',
      replace: true,
    })
    expect(ensure).toHaveBeenCalledTimes(2)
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
