import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createRouter, createMemoryHistory, RouterView } from 'vue-router'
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

/** 화면 폭에 맞는 미디어 쿼리 결과를 돌려주도록 matchMedia를 바꿉니다(jsdom에는 없음). */
function stubViewport(width: number) {
  vi.stubGlobal('matchMedia', (query: string) => {
    const min = /min-width:\s*(\d+)px/.exec(query)
    const max = /max-width:\s*(\d+)px/.exec(query)
    return {
      matches: (!min || width >= Number(min[1])) && (!max || width <= Number(max[1])),
      media: query,
      onchange: null,
      addEventListener: () => {},
      removeEventListener: () => {},
      addListener: () => {},
      removeListener: () => {},
      dispatchEvent: () => false,
    }
  })
}

async function mountLayout(options: { attachTo?: HTMLElement } = {}) {
  const empty = { template: '<div />' }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/',
        // 테스트는 AppLayout을 직접 그리므로 부모 자리에는 RouterView만 둡니다(레이아웃이 두 번 그려지지 않게).
        component: RouterView,
        children: [
          { path: 'services', name: 'service-list', component: empty },
          { path: 'notifications/send', name: 'notification-send', component: empty },
        ],
      },
    ],
  })
  await router.push('/services')
  await router.isReady()
  const wrapper = mount(AppLayout, { attachTo: options.attachTo, global: { plugins: [router] } })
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
  vi.unstubAllGlobals()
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

  it('내 정보 버튼의 이름에 이름·역할을 담고, 누르면 포털의 내 정보로 간다', async () => {
    const fetch = stubAuth()
    const wrapper = await mountLayout()
    const header = wrapper.get('header')

    const account = header.get('a.app-gnb__account')
    expect(account.attributes('href')).toBe(`${PORTAL}/account`)
    expect(account.attributes('aria-label')).toBe('내 정보(김관리 · 관리자)')
    expect(account.get('.x-icon').attributes('data-icon')).toBe('user-02')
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

  // S15P31A406-497: 오른쪽 버튼은 넓은 화면에서도 모바일과 같이 아이콘만 두고, 이름은 aria-label과 팝오버로 알려 준다
  it('헤더 오른쪽 버튼은 글자 없이 같은 크기의 아이콘만 두고 aria-label을 단다(브라우저 기본 툴팁은 두지 않음)', async () => {
    stubAuth()
    getNotifications.mockResolvedValue(page(0))
    const wrapper = await mountLayout()
    const items = wrapper.get('header .app-gnb__end').findAll('.app-gnb__item')

    expect(items.map((item) => item.attributes('aria-label'))).toEqual([
      '배포 포털로 전환',
      '알림',
      '내 정보(김관리 · 관리자)',
      '로그아웃',
    ])
    for (const item of items) {
      expect(item.attributes('title')).toBeUndefined()
      expect(item.text()).toBe('')
      // 네 버튼은 같은 아이콘 버튼 모양(.app-gnb__item)이고, 아이콘은 바탕 없이 같은 크기(sm-md)로 바로 둡니다.
      expect(item.classes()).toContain('app-gnb__item')
      expect(item.get(':scope > .x-icon').attributes('style')).toContain('--x-size-icon-sm-md')
    }
  })

  // S15P31A406-497: 상단 메뉴 버튼도 왼쪽 메뉴와 같은 팝오버를 폭과 관계없이 아래로 띄운다
  it('헤더 오른쪽 버튼은 호버 · 포커스하면 버튼 이름을 아래쪽 팝오버로 띄운다', async () => {
    stubAuth()
    getNotifications.mockResolvedValue(page(4))
    const wrapper = await mountLayout({ attachTo: document.body })
    const items = wrapper.get('header .app-gnb__end').findAll('.app-gnb__item')
    const popoverOf = (item: (typeof items)[number]) =>
      document.getElementById(item.attributes('aria-describedby')!)!

    expect(items.map((item) => popoverOf(item).textContent?.trim())).toEqual([
      '배포 포털로 전환',
      '알림, 읽지 않은 알림 4개',
      '내 정보(김관리 · 관리자)',
      '로그아웃',
    ])
    for (const item of items) {
      const popover = popoverOf(item)
      expect(popover.getAttribute('role')).toBe('tooltip')
      // 오른쪽 끝 버튼에서도 화면 밖으로 넘치지 않게 팝오버 오른쪽 끝을 버튼에 맞춥니다.
      expect(popover.classList).toContain('x-tooltip-float--bottom-end')
      expect(popover.style.display).toBe('none')
      await item.trigger('mouseenter')
      expect(popover.style.display).toBe('')
      await item.trigger('mouseleave')
      expect(popover.style.display).toBe('none')
      await item.trigger('focusin')
      expect(popover.style.display).toBe('')
      await item.trigger('focusout')
      expect(popover.style.display).toBe('none')
    }
    wrapper.unmount()
  })

  it('포털 주소가 없으면 내 정보는 링크 없이 이름·역할을 알려 준다', async () => {
    vi.stubEnv('VITE_PORTAL_URL', '')
    stubAuth()
    const wrapper = await mountLayout()
    const account = wrapper.get('header span.app-gnb__account')

    expect(account.attributes('role')).toBe('img')
    expect(account.attributes('aria-label')).toBe('김관리 · 관리자')
    expect(account.attributes('title')).toBeUndefined()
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
  it('주 메뉴는 1280px 미만에서 글자를 sr-only로 숨기고 화면 읽기 프로그램에 이름을 남긴다', async () => {
    stubAuth()
    const wrapper = await mountLayout()
    const links = wrapper.get('nav[aria-label="주 메뉴"]').findAll('a')

    expect(links.map((link) => link.text())).toEqual([
      '운영 현황',
      '데이터 소스',
      '템플릿 관리',
      '사용자 · 역할',
      '개발 규칙',
      '알림 보내기',
    ])
    for (const link of links) {
      expect(link.classes()).toEqual(expect.arrayContaining(['app-lnb__item']))
      // 브라우저 기본 툴팁(title)은 팝오버와 겹치지 않게 두지 않습니다(S15P31A406-497).
      expect(link.attributes('title')).toBeUndefined()
      // 1280px 미만에서 sr-only로 숨기는 규칙은 app-lnb__label 클래스의 CSS에 있습니다.
      expect(link.get('.app-lnb__label').classes()).toEqual(['app-lnb__label'])
    }
    const current = links.find((link) => link.attributes('aria-current') === 'page')!
    expect(current.text()).toBe('운영 현황')
    expect(current.classes()).toContain('app-lnb__item--current')
  })

  // S15P31A406-497: 메뉴 글자가 숨는 폭에서는 마우스를 올리거나 포커스하면 메뉴 이름을 팝오버로 보여 준다
  describe('아이콘 메뉴 이름 팝오버', () => {
    // 문서에 붙인 레이아웃은 테스트마다 내려 팝오버(body로 옮겨 그림)를 함께 치웁니다.
    const attached: VueWrapper[] = []
    afterEach(() => attached.splice(0).forEach((wrapper) => wrapper.unmount()))
    async function mountAttached() {
      const wrapper = await mountLayout({ attachTo: document.body })
      attached.push(wrapper)
      return wrapper
    }

    function popoverOf(link: Element): HTMLElement {
      return document.getElementById(link.getAttribute('aria-describedby')!)!
    }

    it('아이콘 세로 메뉴(768~1279px)는 호버 · 포커스하면 오른쪽에 메뉴 이름을 띄운다', async () => {
      stubViewport(1024)
      stubAuth()
      const wrapper = await mountAttached()
      const link = wrapper.get('nav[aria-label="주 메뉴"] a[href="/data-sources"]')
      const popover = popoverOf(link.element)

      expect(popover.getAttribute('role')).toBe('tooltip')
      expect(popover.textContent?.trim()).toBe('데이터 소스')
      expect(popover.classList).toContain('x-tooltip-float--right')
      expect(popover.style.display).toBe('none')

      await link.trigger('mouseenter')
      expect(popover.style.display).toBe('')
      await link.trigger('mouseleave')
      expect(popover.style.display).toBe('none')

      await link.trigger('focusin')
      expect(popover.style.display).toBe('')
      await link.trigger('focusout')
      expect(popover.style.display).toBe('none')
      // 메뉴마다 하나씩 둡니다.
      const links = wrapper.get('nav[aria-label="주 메뉴"]').findAll('a')
      expect(links.map((item) => popoverOf(item.element).textContent?.trim())).toEqual(
        links.map((item) => item.text()),
      )
    })

    it('가로 메뉴(768px 미만)는 아래로 띄운다', async () => {
      stubViewport(375)
      stubAuth()
      const wrapper = await mountAttached()
      const link = wrapper.get('nav[aria-label="주 메뉴"] a[href="/services"]')
      const popover = popoverOf(link.element)

      expect(popover.textContent?.trim()).toBe('운영 현황')
      expect(popover.classList).toContain('x-tooltip-float--bottom')
    })

    it('글자가 보이는 1280px 이상에서는 띄우지 않는다', async () => {
      stubViewport(1440)
      stubAuth()
      const wrapper = await mountAttached()
      const links = wrapper.get('nav[aria-label="주 메뉴"]').findAll('a')

      expect(links.length).toBeGreaterThan(0)
      for (const link of links) expect(link.attributes('aria-describedby')).toBeUndefined()
    })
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
