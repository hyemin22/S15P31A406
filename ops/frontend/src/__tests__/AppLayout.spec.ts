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
          { path: 'notifications/send', name: 'notification-send', component: empty },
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
  it('GS 심벌 로고 옆 GSCode 오른쪽에 「운영 관리」가 좁은 화면에서도 보인다', async () => {
    stubAuth()
    const wrapper = await mountLayout()
    const home = wrapper.get('header a[href="/"]')

    expect(home.get('img[alt=""]').attributes('src')).toContain('gs-symbol')
    const title = home.get('span.app-gnb__title')
    const service = home.get('span.app-gnb__service')
    expect(title.text()).toBe('GSCode')
    expect(service.text()).toBe('운영 관리')
  })

  it('GSCode · GS칼텍스 개발 플랫폼 · 운영 관리 순서로 두고, 가운데 보조 글자는 좁은 화면에서 숨긴다', async () => {
    stubAuth()
    const wrapper = await mountLayout()
    const home = wrapper.get('header a[href="/"]')
    const subtitle = home.get('span.app-gnb__subtitle')

    expect(home.text()).toBe('GSCodeGS칼텍스 개발 플랫폼·운영 관리')
    expect(subtitle.text()).toBe('GS칼텍스 개발 플랫폼·')
    // 768px 미만에서 숨기는 규칙은 app-gnb__subtitle 클래스의 CSS에 있습니다.
    expect(subtitle.classes()).toEqual(['app-gnb__subtitle'])
  })

  it('내 정보 버튼의 이름과 툴팁에 이름·역할을 담고, 누르면 포털의 내 정보로 간다', async () => {
    const fetch = stubAuth()
    const wrapper = await mountLayout()
    const header = wrapper.get('header')

    const account = header.get('a.app-gnb__account')
    expect(account.attributes('href')).toBe(`${PORTAL}/account`)
    expect(account.attributes('aria-label')).toBe('내 정보(김관리 · 관리자)')
    expect(account.attributes('title')).toBe('내 정보(김관리 · 관리자)')
    expect(fetch).toHaveBeenCalledWith(
      `${AUTH}/api/v1/users/me`,
      expect.objectContaining({ headers: { Authorization: 'Bearer test-access-token' } }),
    )
  })

  it('헤더 오른쪽 전환 버튼으로 배포 포털의 앱 스토어로 간다(S15P31A406-388)', async () => {
    stubAuth()
    const wrapper = await mountLayout()
    const button = wrapper.get('header [data-testid="switch-portal"]')

    expect(button.attributes('href')).toBe(`${PORTAL}/apps`)
    expect(button.attributes('aria-label')).toBe('배포 포털로 전환')
    expect(button.attributes('title')).toBe('배포 포털로 전환')
  })

  it.each([
    ['포털 주소가 없는 관리자', 'ADMIN', ''],
    ['관리자가 아닌 회원', 'REVIEWER', PORTAL],
  ])('%s에게는 전환 버튼을 숨긴다', async (_who, role, portal) => {
    vi.stubEnv('VITE_PORTAL_URL', portal)
    stubAuth({
      profile: Response.json({ data: { memberId: 1, name: '김승인', email: 'a@x.invalid', role } }),
    })
    const wrapper = await mountLayout()

    expect(wrapper.find('header [data-testid="switch-portal"]').exists()).toBe(false)
  })

  // S15P31A406-497: 오른쪽 버튼은 넓은 화면에서도 모바일과 같이 아이콘만 두고, 이름은 aria-label · title로 알려 준다
  it('헤더 오른쪽 버튼은 글자 없이 아이콘만 두고 aria-label과 툴팁을 단다', async () => {
    stubAuth()
    getNotifications.mockResolvedValue(page(0))
    const wrapper = await mountLayout()
    const items = wrapper.get('header .app-gnb__end').findAll('.app-gnb__item')

    expect(items.map((item) => [item.attributes('aria-label'), item.attributes('title')])).toEqual([
      ['배포 포털로 전환', '배포 포털로 전환'],
      ['알림', '알림'],
      ['내 정보(김관리 · 관리자)', '내 정보(김관리 · 관리자)'],
      ['로그아웃', '로그아웃'],
    ])
    for (const item of items) {
      expect(item.text()).toBe('')
      expect(item.find('.x-icon').exists()).toBe(true)
    }
  })

  it('포털 주소가 없으면 내 정보는 링크 없이 툴팁으로 이름·역할을 알려 준다', async () => {
    vi.stubEnv('VITE_PORTAL_URL', '')
    stubAuth()
    const wrapper = await mountLayout()
    const account = wrapper.get('header span.app-gnb__account')

    expect(account.attributes('role')).toBe('img')
    expect(account.attributes('aria-label')).toBe('김관리 · 관리자')
    expect(account.attributes('title')).toBe('김관리 · 관리자')
    expect(account.text()).toBe('')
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

    expect(wrapper.find('header .app-gnb__account').exists()).toBe(false)
    expect(wrapper.find('button[aria-label="로그아웃"]').exists()).toBe(false)
    expect(wrapper.find(`header a[href="${PORTAL}/notifications"]`).exists()).toBe(true)
  })

  it('로그인을 확인하지 않는 로컬 모드는 사용자 메뉴를 숨긴다', async () => {
    session.loginRequired = false
    const fetch = stubAuth()
    const wrapper = await mountLayout()

    expect(wrapper.find('header .app-gnb__account').exists()).toBe(false)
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
      '데이터 소스',
      '템플릿 관리',
      '사용자 · 역할',
      '개발 규칙',
      '알림 보내기',
    ])
    for (const link of links) {
      expect(link.classes()).toEqual(expect.arrayContaining(['app-lnb__item']))
      const label = link.get('.app-lnb__label')
      expect(label.text()).toBe(link.attributes('title'))
      // 768px 미만에서 sr-only로 숨기는 규칙은 app-lnb__label 클래스의 CSS에 있습니다.
      expect(label.classes()).toEqual(['app-lnb__label'])
    }
    const current = links.find((link) => link.attributes('aria-current') === 'page')!
    expect(current.text()).toBe('운영 현황')
    expect(current.classes()).toContain('app-lnb__item--current')
  })

  it('읽지 않은 알림 수를 알림 버튼에 표시하고, 실패하면 알려 준다', async () => {
    stubAuth()
    getNotifications.mockResolvedValue(page(4))
    const wrapper = await mountLayout()
    const bell = wrapper.get(`header a[href="${PORTAL}/notifications"]`)
    expect(bell.attributes('aria-label')).toBe('알림, 읽지 않은 알림 4개')
    expect(bell.text()).toBe('4')

    getNotifications.mockRejectedValue(new Error('down'))
    const failed = await mountLayout()
    expect(failed.get(`header a[href="${PORTAL}/notifications"]`).attributes('aria-label')).toBe(
      '알림 (읽지 않은 알림 수를 불러오지 못했습니다)',
    )
  })

  // 내 알림은 배포 포털로 옮겼습니다. 운영 관리 주 메뉴에는 알림 보내기만 둡니다.
  it('알림 버튼은 배포 포털의 내 알림으로 가고, 주 메뉴의 알림 보내기는 운영 관리 화면으로 간다', async () => {
    stubAuth()
    const wrapper = await mountLayout()

    const bell = wrapper.get('header .app-gnb__bell')
    expect(bell.element.tagName).toBe('A')
    expect(bell.attributes('href')).toBe(`${PORTAL}/notifications`)
    const send = wrapper.get('nav[aria-label="주 메뉴"] a[href="/notifications/send"]')
    expect(send.text()).toBe('알림 보내기')
    expect(send.find('.x-icon').exists()).toBe(true)
  })

  it('포털 주소가 없으면 알림 버튼은 링크 없이 읽지 않은 수만 보여 준다', async () => {
    vi.stubEnv('VITE_PORTAL_URL', '')
    stubAuth()
    getNotifications.mockResolvedValue(page(2))
    const wrapper = await mountLayout()

    const bell = wrapper.get('header .app-gnb__bell')
    expect(bell.element.tagName).toBe('SPAN')
    expect(bell.attributes('href')).toBeUndefined()
    expect(bell.attributes('role')).toBe('img')
    expect(bell.attributes('aria-label')).toBe('알림, 읽지 않은 알림 2개')
    expect(bell.text()).toBe('2')
  })
})
