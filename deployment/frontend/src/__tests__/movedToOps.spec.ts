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

  // 사용자 · 역할(S15P31A406-267), 앱 관리 · 데이터 소스(S15P31A406-306)
  it.each([
    ['/admin/users', 'user-management-moved', 'user-management', '/users'],
    ['/admin/apps', 'admin-apps-moved', 'admin-apps', '/services'],
    ['/admin/data-sources', 'data-source-admin-moved', 'data-source-admin', '/data-sources'],
  ])(
    '예전 주소 %s는 메뉴·화면 없이 운영 관리의 같은 화면으로 보낸다',
    async (path, name, oldName, opsPath) => {
      expect(router.getRoutes().some((item) => item.name === oldName)).toBe(false)
      const moved = router.getRoutes().find((item) => item.name === name)
      expect(router.resolve(path).name).toBe(name)
      const beforeEnter = moved?.beforeEnter
      if (typeof beforeEnter !== 'function') throw new Error('예전 주소에 이동 가드가 없습니다.')
      const enter = () =>
        Reflect.apply(beforeEnter, undefined, [
          router.resolve(path),
          router.currentRoute.value,
          () => {},
        ])
      // jsdom은 주소 이동을 하지 않으므로 이동을 멈췄는지(false)로 확인합니다.
      vi.stubEnv('VITE_OPS_URL', 'https://admin.example.invalid')
      expect(opsUrl(opsPath)).toBe(`https://admin.example.invalid${opsPath}`)
      expect(await enter()).toBe(false)
      // 운영 관리 주소가 없으면 404 화면을 보여 줍니다.
      vi.stubEnv('VITE_OPS_URL', '')
      expect(await enter()).toBe(true)
    },
  )
})
