import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { createSession } from '@/auth/session'
import type * as serviceApi from '@/api/service'
import type * as notificationApi from '@/api/notification'

// 화면을 열 때마다 새 세션으로 인증 서버 응답(토큰의 역할)을 바꿔 봅니다.
let session = createSession('https://auth.example.invalid', 'https://portal.example.invalid')
vi.mock('@/auth/session', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/auth/session')>()),
  getSession: () => session,
}))
vi.mock('@/api/service', async (importOriginal) => ({
  ...(await importOriginal<typeof serviceApi>()),
  getOverviewSummary: vi.fn<typeof serviceApi.getOverviewSummary>(async () => ({
    total: 0,
    running: { count: 0, reviewing: 0 },
    unhealthy: { count: 0, unknown: 0 },
    inactive: 0,
    stopped: { count: 0, stopped: 0, archived: 0 },
    lifecycleHalted: { halted: false, gapDates: [] },
    checkedAt: '2026-10-19T14:02:00+09:00',
  })),
  getServiceList: vi.fn<typeof serviceApi.getServiceList>(async () => ({
    items: [],
    page: 1,
    totalCount: 0,
  })),
}))
vi.mock('@/api/notification', async (importOriginal) => ({
  ...(await importOriginal<typeof notificationApi>()),
  getNotifications: vi.fn<typeof notificationApi.getNotifications>(async () => ({
    items: [],
    page: 1,
    size: 1,
    totalCount: 0,
    unreadCount: 0,
  })),
}))

const { default: App } = await import('../App.vue')
const { default: router } = await import('../router')
const { getOverviewSummary, getServiceList } = await import('@/api/service')
const { getNotifications } = await import('@/api/notification')

afterEach(() => {
  vi.restoreAllMocks()
  vi.mocked(getOverviewSummary).mockClear()
  vi.mocked(getServiceList).mockClear()
  vi.mocked(getNotifications).mockClear()
})

function jwt(roles: string[]) {
  const exp = Math.floor((Date.now() + 900_000) / 1000)
  const payload = btoa(JSON.stringify({ sub: '1', roles, exp }))
  return `header.${payload.replace(/=+$/, '')}.signature`
}

async function openAs(roles: string[], path: string) {
  session = createSession('https://auth.example.invalid', 'https://portal.example.invalid')
  const fetch = vi
    .spyOn(globalThis, 'fetch')
    .mockResolvedValue(Response.json({ data: { accessToken: jwt(roles) } }))
  await router.push(path)
  const wrapper = mount(App, { global: { plugins: [router, createPinia()] } })
  await flushPromises()
  return { wrapper, fetch }
}

describe('관리자 전용 운영 관리', () => {
  it.each([['DEVELOPER'], ['REVIEWER']])(
    '%s이면 운영 관리 화면 대신 권한 없음 안내만 보여 준다',
    async (role) => {
      const { wrapper, fetch } = await openAs([role], '/services')

      expect(router.currentRoute.value.name).toBe('forbidden')
      expect(wrapper.find('h1').text()).toBe('권한이 없습니다')
      expect(wrapper.find('a').attributes('href')).toBe('https://portal.example.invalid/')
      expect(wrapper.find('nav').exists()).toBe(false)
      expect(wrapper.text()).not.toContain('운영 현황')
      expect(document.title).toBe('권한 없음 | GSCode 운영 관리')
      // 로그인 확인 말고는 아무 API도 부르지 않습니다.
      expect(fetch).toHaveBeenCalledOnce()
      expect(getOverviewSummary).not.toHaveBeenCalled()
      expect(getServiceList).not.toHaveBeenCalled()
      expect(getNotifications).not.toHaveBeenCalled()
    },
  )

  it('ADMIN이면 기존 운영 관리 화면을 보여 준다', async () => {
    const { wrapper } = await openAs(['ADMIN'], '/services')

    expect(router.currentRoute.value.name).toBe('service-list')
    expect(wrapper.find('h2').text()).toBe('운영 현황')
    expect(wrapper.find('nav').exists()).toBe(true)
    expect(document.title).toBe('운영 현황 | GSCode 운영 관리')
  })

  it('ADMIN이 권한 없음 주소로 들어오면 운영 현황으로 보낸다', async () => {
    await openAs(['ADMIN'], '/forbidden')

    expect(router.currentRoute.value.name).toBe('service-list')
  })
})
