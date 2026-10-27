import { afterEach, describe, expect, it, vi } from 'vitest'
import router from '@/router'
import { moveToOps, opsUrl } from '@/router/movedToOps'

afterEach(() => vi.unstubAllEnvs())

describe('운영 관리로 옮긴 화면', () => {
  it('운영 관리 주소에 경로를 붙이고, 주소가 없거나 https가 아니면 null이다', () => {
    expect(opsUrl('/users', 'https://admin.example.invalid/ignored')).toBe(
      'https://admin.example.invalid/users',
    )
    expect(opsUrl('/users', '')).toBeNull()
    expect(opsUrl('/users', 'http://admin.example.invalid')).toBeNull()
  })

  it('운영 관리 주소가 있으면 그리로 보내고 포털 이동을 멈춘다', () => {
    const navigate = vi.fn<(url: string) => void>()
    expect(moveToOps('/users', navigate, 'https://admin.example.invalid')).toBe(false)
    expect(navigate).toHaveBeenCalledWith('https://admin.example.invalid/users')
  })

  it('운영 관리 주소가 없으면 이동을 그대로 둔다', () => {
    const navigate = vi.fn<(url: string) => void>()
    expect(moveToOps('/users', navigate, '')).toBe(true)
    expect(navigate).not.toHaveBeenCalled()
  })

  it('예전 사용자 · 역할 주소는 메뉴·화면 없이 운영 관리 사용자 화면으로 보낸다', async () => {
    expect(router.getRoutes().some((item) => item.name === 'user-management')).toBe(false)
    const moved = router.getRoutes().find((item) => item.name === 'user-management-moved')
    expect(router.resolve('/admin/users').name).toBe('user-management-moved')
    const beforeEnter = moved?.beforeEnter
    if (typeof beforeEnter !== 'function') throw new Error('예전 주소에 이동 가드가 없습니다.')
    const enter = () =>
      Reflect.apply(beforeEnter, undefined, [
        router.resolve('/admin/users'),
        router.currentRoute.value,
        () => {},
      ])
    // jsdom은 주소 이동을 하지 않으므로 이동을 멈췄는지(false)로 확인합니다.
    vi.stubEnv('VITE_OPS_URL', 'https://admin.example.invalid')
    expect(opsUrl('/users')).toBe('https://admin.example.invalid/users')
    expect(await enter()).toBe(false)
    // 운영 관리 주소가 없으면 404 화면을 보여 줍니다.
    vi.stubEnv('VITE_OPS_URL', '')
    expect(await enter()).toBe(true)
  })
})
