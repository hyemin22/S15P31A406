import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createRouter, createMemoryHistory } from 'vue-router'
import AppLayout from '@/components/layout/AppLayout.vue'
import type * as notificationApi from '@/api/notification'

// 헤더(S15P31A406-266): 배포 포털 헤더와 같은 로고·사용자 메뉴·로그아웃과 알림 버튼
const session = vi.hoisted(() => ({
  loginRequired: true,
  accessToken: vi.fn<() => Promise<string>>(async () => 'test-access-token'),
  redirectToLogin: vi.fn<() => void>(),
}))
vi.mock('@/auth/session', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/auth/session')>()),
  getSession: () => session,
}))

const getNotifications = vi.hoisted(() => vi.fn<typeof notificationApi.getNotifications>())
vi.mock('@/api/notification', async (importOriginal) => ({
  ...(await importOriginal<typeof notificationApi>()),
  getNotifications,
}))

const AUTH = 'https://auth.example.invalid'
const PORTAL = 'https://portal.example.invalid'

function page(unreadCount: number) {
  return { items: [], page: 1, totalCount: 0, unreadCount }
}

/** 인증 서버의 본인 정보와 로그아웃 응답을 정합니다. */
function stubAuth(options: { profile?: Response; logout?: Response } = {}) {
  return vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
    const url = String(input)
    if (url === `${AUTH}/api/v1/users/me`) {
      return (
        options.profile ??
        Response.json({
          data: { memberId: 1, name: '김관리', email: 'a@x.invalid', role: 'ADMIN' },
        })
      )
    }
    if (url === `${AUTH}/api/v1/auth/logout`) {
      return options.logout ?? new Response(null, { status: 204 })
    }
    throw new Error(`unexpected ${url}`)
  })
}

async function mountLayout() {
  const empty = { template: '<div />' }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/',
        component: AppLayout,
        children: [
          { path: 'services', name: 'service-list', component: empty },
          { path: 'notifications', name: 'notifications', component: empty },
        ],
      },
    ],
  })
  await router.push('/services')
  await router.isReady()
  const wrapper = mount(AppLayout, { global: { plugins: [router] } })
  await flushPromises()
  return wrapper
}

beforeEach(() => {
  vi.stubEnv('VITE_AUTH_BASE_URL', AUTH)
  vi.stubEnv('VITE_PORTAL_URL', PORTAL)
  session.loginRequired = true
  getNotifications.mockResolvedValue(page(0))
})
afterEach(() => {
  vi.unstubAllEnvs()
  vi.restoreAllMocks()
  session.redirectToLogin.mockReset()
  getNotifications.mockReset()
})

describe('운영 관리 헤더', () => {
  it('GSC 로고 옆 GSCode 오른쪽에 「운영 관리」가 좁은 화면에서도 보인다', async () => {
    stubAuth()
    const wrapper = await mountLayout()
    const home = wrapper.get('header a[href="/"]')

    expect(home.find('svg rect[fill="#005eb8"]').exists()).toBe(true)
    const title = home.get('span.font-bold')
    const service = home.get('span.border-l')
    expect(title.text()).toBe('GSCode')
    expect(service.text()).toBe('운영 관리')
    expect(service.classes()).not.toContain('hidden')
  })

  it('「운영 관리」 오른쪽의 「GS칼텍스 개발 플랫폼」 보조 글자는 좁은 화면에서 숨긴다', async () => {
    stubAuth()
    const wrapper = await mountLayout()
    const subtitle = wrapper
      .get('header a[href="/"]')
      .findAll('span')
      .find((span) => span.text().endsWith('GS칼텍스 개발 플랫폼'))!

    expect(subtitle.text()).toBe('·GS칼텍스 개발 플랫폼')
    expect(subtitle.classes()).toEqual(expect.arrayContaining(['hidden', 'md:flex', 'text-xs']))
  })

  it('이름·역할을 보여 주고, 누르면 포털의 내 정보로 간다', async () => {
    const fetch = stubAuth()
    const wrapper = await mountLayout()
    const header = wrapper.get('header')

    const account = header.get('a[aria-label="내 정보"]')
    expect(account.attributes('href')).toBe(`${PORTAL}/account`)
    expect(account.text()).toContain('김관리')
    expect(account.text()).toContain('관리자')
    expect(fetch).toHaveBeenCalledWith(
      `${AUTH}/api/v1/users/me`,
      expect.objectContaining({ headers: { Authorization: 'Bearer test-access-token' } }),
    )
  })

  it('로그아웃하면 인증 서버 세션을 끝내고 포털 로그인으로 보낸다', async () => {
    const fetch = stubAuth()
    const wrapper = await mountLayout()

    await wrapper.get('button[aria-label="로그아웃"]').trigger('click')
    await flushPromises()
    expect(fetch).toHaveBeenCalledWith(
      `${AUTH}/api/v1/auth/logout`,
      expect.objectContaining({
        method: 'POST',
        credentials: 'include',
        headers: { 'X-CSRF-Protection': '1' },
      }),
    )
    expect(session.redirectToLogin).toHaveBeenCalled()
  })

  it('로그아웃에 실패하면 안내만 보여 주고 화면에 머문다', async () => {
    stubAuth({ logout: new Response(null, { status: 500 }) })
    const wrapper = await mountLayout()

    await wrapper.get('button[aria-label="로그아웃"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[role="alert"]').text()).toContain('로그아웃하지 못했습니다')
    expect(session.redirectToLogin).not.toHaveBeenCalled()
  })

  it('본인 정보를 불러오지 못하면 사용자 메뉴를 숨기고 알림 버튼은 둔다', async () => {
    stubAuth({ profile: new Response(null, { status: 503 }) })
    const wrapper = await mountLayout()

    expect(wrapper.find('a[aria-label="내 정보"]').exists()).toBe(false)
    expect(wrapper.find('button[aria-label="로그아웃"]').exists()).toBe(false)
    expect(wrapper.find('header a[href="/notifications"]').exists()).toBe(true)
  })

  it('로그인을 확인하지 않는 로컬 모드는 사용자 메뉴를 숨긴다', async () => {
    session.loginRequired = false
    const fetch = stubAuth()
    const wrapper = await mountLayout()

    expect(wrapper.find('a[aria-label="내 정보"]').exists()).toBe(false)
    expect(fetch).not.toHaveBeenCalled()
  })

  // S15P31A406-297: 좁은 화면 주 메뉴는 가로 스크롤 대신 아이콘만 보여 준다
  // S15P31A406-306: 앱 관리 · 데이터 소스가 더해져 배포 포털처럼 md 미만을 아이콘만 둔다
  it('주 메뉴는 md 미만에서 글자를 sr-only로 숨기고 툴팁으로 이름을 알려 준다', async () => {
    stubAuth()
    const wrapper = await mountLayout()
    const links = wrapper.get('nav[aria-label="주 메뉴"]').findAll('a')

    expect(links.map((link) => link.attributes('title'))).toEqual([
      '운영 현황',
      '비활성 서비스',
      '앱 관리',
      '데이터 소스',
      '템플릿 관리',
      '사용자 · 역할',
      '개발 규칙',
    ])
    for (const link of links) {
      expect(link.classes()).toEqual(
        expect.arrayContaining(['w-11', 'justify-center', 'md:w-auto', 'md:px-3']),
      )
      const label = link.get('span')
      expect(label.text()).toBe(link.attributes('title'))
      expect(label.classes()).toEqual(['sr-only', 'md:not-sr-only'])
    }
    const current = links.find((link) => link.attributes('aria-current') === 'page')!
    expect(current.text()).toBe('운영 현황')
    expect(current.classes()).toContain('bg-sidebar-accent')
  })

  it('읽지 않은 알림 수를 알림 버튼에 표시하고, 실패하면 알려 준다', async () => {
    stubAuth()
    getNotifications.mockResolvedValue(page(4))
    const wrapper = await mountLayout()
    const bell = wrapper.get('header a[href="/notifications"]')
    expect(bell.attributes('aria-label')).toBe('알림, 읽지 않은 알림 4개')
    expect(bell.text()).toBe('4')

    getNotifications.mockRejectedValue(new Error('down'))
    const failed = await mountLayout()
    expect(failed.get('header a[href="/notifications"]').attributes('aria-label')).toBe(
      '알림 (읽지 않은 알림 수를 불러오지 못했습니다)',
    )
  })
})
