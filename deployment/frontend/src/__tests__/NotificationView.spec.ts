// 내 알림(NOTI-01~03, S15P31A406-497): 알림 링크가 포털 경로 · 운영 관리 경로 · https 주소일 때 어디로 열리는지와 읽음 처리를 봅니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { memberId: '1', roles: ['ADMIN'] } },
  }),
}))

const api = vi.hoisted(() => ({
  getNotifications: vi.fn<typeof import('@/api/notification').getNotifications>(),
  markNotificationRead: vi.fn<typeof import('@/api/notification').markNotificationRead>(),
  markAllNotificationsRead: vi.fn<typeof import('@/api/notification').markAllNotificationsRead>(),
}))
vi.mock('@/api/notification', () => api)

vi.mock('@/components/layout/unreadNotifications', () => ({
  useUnreadNotifications: () => ({
    refreshUnreadCount: vi.fn<() => Promise<void>>(async () => {}),
  }),
}))

// jsdom은 다른 출처로 옮겨 가지 않으므로 운영 관리로 옮기는 함수에 넘긴 경로를 봅니다. 주소 계산(opsUrl)은 그대로 씁니다.
const navigateToOps = vi.hoisted(() => vi.fn<(url: string) => void>())
vi.mock('@/router/movedToOps', async (importOriginal) => {
  const original = await importOriginal<typeof import('@/router/movedToOps')>()
  return {
    ...original,
    moveToOps: (path: string) => original.moveToOps(path, navigateToOps),
  }
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'

import type { NotificationItem } from '../api/notification'
import router from '../router'
import NotificationView from '../views/NotificationView.vue'

function item(url: string | null): NotificationItem {
  return {
    notificationId: 7,
    title: '서비스 장애',
    content: '채용 현황 서비스가 응답하지 않습니다.',
    url,
    createdAt: '2026-11-04T10:00:00+09:00',
    checkedAt: null,
  }
}

async function mountWith(url: string | null) {
  api.getNotifications.mockResolvedValue({
    data: [item(url)],
    page: 1,
    totalCount: 1,
    unreadCount: 1,
  })
  await router.push('/notifications')
  const wrapper = mount(NotificationView, {
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

enableAutoUnmount(afterEach)

beforeEach(() => {
  api.markNotificationRead.mockResolvedValue(undefined)
  vi.spyOn(window, 'open').mockReturnValue(null)
})

afterEach(() => {
  vi.clearAllMocks()
  vi.restoreAllMocks()
  vi.unstubAllEnvs()
})

describe('NotificationView', () => {
  it('포털 경로 알림은 읽음으로 바꾸고 포털 안에서 이동한다', async () => {
    const wrapper = await mountWith('/apps/3')
    const button = wrapper.find('.notifications__open')
    expect(button.classes()).toContain('notifications__open--link')

    await button.trigger('click')
    await flushPromises()

    expect(api.markNotificationRead).toHaveBeenCalledWith(7)
    expect(router.currentRoute.value.fullPath).toBe('/apps/3')
    expect(navigateToOps).not.toHaveBeenCalled()
    expect(window.open).not.toHaveBeenCalled()
  })

  it.each(['/services', '/services/12?view=app', '/notifications/send', '/users', '/rules'])(
    '운영 관리 경로 %s는 운영 관리 주소가 있으면 읽음으로 바꾸고 같은 탭에서 운영 관리로 옮긴다',
    async (path) => {
      vi.stubEnv('VITE_OPS_URL', 'https://admin.example.invalid')
      const wrapper = await mountWith(path)
      const button = wrapper.find('.notifications__open')
      expect(button.classes()).toContain('notifications__open--link')

      await button.trigger('click')
      await flushPromises()

      expect(api.markNotificationRead).toHaveBeenCalledWith(7)
      expect(navigateToOps).toHaveBeenCalledWith(`https://admin.example.invalid${path}`)
      expect(router.currentRoute.value.fullPath).toBe('/notifications')
      expect(window.open).not.toHaveBeenCalled()
    },
  )

  it('운영 관리 주소가 없으면 운영 관리 경로 알림은 열지 않고 읽음으로만 바꾼다', async () => {
    vi.stubEnv('VITE_OPS_URL', '')
    const wrapper = await mountWith('/services/12')
    const button = wrapper.find('.notifications__open')
    expect(button.classes()).not.toContain('notifications__open--link')

    await button.trigger('click')
    await flushPromises()

    expect(api.markNotificationRead).toHaveBeenCalledWith(7)
    expect(navigateToOps).not.toHaveBeenCalled()
    expect(router.currentRoute.value.fullPath).toBe('/notifications')
    // 읽음 처리 뒤 목록을 다시 읽습니다.
    expect(api.getNotifications).toHaveBeenCalledTimes(2)
  })

  it('https 주소는 새 탭(noopener)으로 열고 읽음으로 바꾼다', async () => {
    const wrapper = await mountWith('https://docs.example.invalid/guide?step=2')
    const button = wrapper.find('.notifications__open')
    expect(button.classes()).toContain('notifications__open--link')

    await button.trigger('click')
    await flushPromises()

    expect(window.open).toHaveBeenCalledWith(
      'https://docs.example.invalid/guide?step=2',
      '_blank',
      'noopener',
    )
    expect(api.markNotificationRead).toHaveBeenCalledWith(7)
    expect(router.currentRoute.value.fullPath).toBe('/notifications')
    expect(navigateToOps).not.toHaveBeenCalled()
  })

  it.each([
    'http://docs.example.invalid',
    'javascript:alert(1)',
    '//evil.example.invalid/services',
    '/\\evil.example.invalid',
    '/unknown',
  ])('열 수 없는 주소 %s는 이동하지 않고 읽음으로만 바꾼다', async (url) => {
    vi.stubEnv('VITE_OPS_URL', 'https://admin.example.invalid')
    const wrapper = await mountWith(url)
    const button = wrapper.find('.notifications__open')
    expect(button.classes()).not.toContain('notifications__open--link')

    await button.trigger('click')
    await flushPromises()

    expect(api.markNotificationRead).toHaveBeenCalledWith(7)
    expect(window.open).not.toHaveBeenCalled()
    expect(navigateToOps).not.toHaveBeenCalled()
    expect(router.currentRoute.value.fullPath).toBe('/notifications')
  })
})
