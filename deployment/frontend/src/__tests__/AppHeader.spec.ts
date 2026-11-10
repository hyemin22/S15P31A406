// 헤더의 사용자 메뉴와 알림 버튼, 알림 화면(S15P31A406-266). 알림은 운영 관리 백엔드가 응답합니다.
vi.mock('@/auth/runtime', async () => {
  const { ref } = await import('vue')
  const session = {
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    logout: vi.fn<() => Promise<void>>(async () => {}),
    info: ref<Record<string, unknown> | null>(null),
    busy: ref(false),
    error: ref(''),
    // 내 정보(AuthView)가 함께 읽는 값
    initialized: ref(true),
    loggingOut: ref(false),
    notice: ref(''),
  }
  return { getSession: () => session }
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { getSession } from '@/auth/runtime'
import type { NotificationItem } from '../api/notification'
import App from '../App.vue'
import router from '../router'
import { clearOnboardingRequest, requestNewMemberOnboarding } from '@/lib/onboarding'
import { stubWebLocks } from './helpers/webLocks'

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function notification(id: number, overrides: Partial<NotificationItem> = {}): NotificationItem {
  return {
    notificationId: id,
    title: `[장애] 판매량 대시보드 ${id}`,
    content: '검사 주소 https://sales.gscode.co.kr',
    url: '/services/3',
    createdAt: '2026-10-27T09:30:00+09:00',
    checkedAt: null,
    ...overrides,
  }
}

const wrappers: VueWrapper[] = []
function signInAs(roles: string[]) {
  getSession().info.value = {
    employeeNo: null,
    department: null,
    memberId: '11',
    name: '홍길동',
    email: 'developer@example.invalid',
    roles,
    expiresAt: Date.now() + 900000,
  }
}
let locks: ReturnType<typeof stubWebLocks>
beforeEach(() => {
  signInAs(['DEVELOPER'])
  locks = stubWebLocks()
})
afterEach(() => {
  wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  locks.restore()
  vi.unstubAllGlobals()
  vi.unstubAllEnvs()
  vi.mocked(getSession().invalidate).mockClear()
  clearOnboardingRequest()
  localStorage.clear()
})

/** 알림 API는 notifications로, 나머지 업무 API는 빈 목록으로 답합니다. */
function stubFetch(notifications: (url: string, init?: RequestInit) => Response) {
  const fetch = vi.fn<typeof globalThis.fetch>(async (input, init) => {
    const url = String(input)
    if (url.startsWith('/api/v1/notifications')) return notifications(url, init)
    if (url === '/api/v1/dashboard/me')
      return jsonResponse(200, {
        data: {
          summary: {
            total: 0,
            projectLimit: 5,
            developing: 0,
            pendingReview: 0,
            operating: 0,
            stopped: 0,
          },
          projects: [],
        },
      })
    return jsonResponse(200, { data: [], page: 1, totalCount: 0 })
  })
  vi.stubGlobal('fetch', fetch)
  return fetch
}

async function mountAt(path: string, options: { attachTo?: HTMLElement } = {}) {
  await router.push(path)
  await router.isReady()
  const wrapper = mount(App, {
    attachTo: options.attachTo,
    global: { plugins: [router], stubs: { AppNavigation: true } },
  })
  wrappers.push(wrapper)
  await flushPromises()
  return wrapper
}

function bell(wrapper: VueWrapper) {
  return wrapper.find('header a[href="/notifications"]')
}

describe('헤더', () => {
  it('신규 회원은 탭마다 한 번씩 자동 안내하고 재방문에는 수동으로 다시 볼 수 있다', async () => {
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }))
    requestNewMemberOnboarding('11')
    const wrapper = await mountAt('/apps', { attachTo: document.body })
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain(
      '필요한 앱을 먼저 찾아보세요',
    )
    for (const [path, title] of [
      ['/dashboard', '내 앱은 여기서 관리해요'],
      ['/inquiries', '해결하기 어려운 문제를 문의하세요'],
      ['/settings/ai-connections', 'AI 도구 연결을 확인해요'],
    ]) {
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
      await flushPromises()
      await router.push(path!)
      await flushPromises()
      expect(document.querySelector('[role="dialog"]')?.textContent).toContain(title)
      expect(wrapper.get('.app-shell').attributes('inert')).toBeDefined()
    }
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()
    await router.push('/apps')
    await flushPromises()
    expect(document.querySelector('[role="dialog"]')).toBeNull()
    expect(wrapper.get('.app-shell').attributes('inert')).toBeUndefined()
    await wrapper.get('#app-gnb-help').trigger('click')
    await flushPromises()
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain(
      '필요한 앱을 먼저 찾아보세요',
    )
  })
  it.each([
    ['/inquiries?mine=true', '해결하기 어려운 문제를 문의하세요'],
    ['/settings/ai-connections', 'AI 도구 연결을 확인해요'],
  ])('%s에서 헤더의 시작 안내를 누르면 현재 탭의 안내만 연다', async (path, title) => {
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }))
    const wrapper = await mountAt(path!, { attachTo: document.body })
    await wrapper.get('#app-gnb-help').trigger('click')
    await flushPromises()
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain(title)
    expect(router.currentRoute.value.fullPath).toBe(path)
  })
  it('신규 가입 후 첫 렌더에서도 안내를 띄우고 배경을 조작하지 못하게 한다', async () => {
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }))
    requestNewMemberOnboarding('11')
    const wrapper = await mountAt('/apps', { attachTo: document.body })
    expect(document.querySelector('[role="dialog"]')?.textContent).toContain(
      '필요한 앱을 먼저 찾아보세요',
    )
    expect(wrapper.get('.app-shell').attributes('inert')).toBeDefined()
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()
    expect(wrapper.get('.app-shell').attributes('inert')).toBeUndefined()
  })
  it('GS 심벌 로고와 이름·역할을 담은 내 정보 버튼, 로그아웃을 보여 준다', async () => {
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }))
    const wrapper = await mountAt('/apps')
    const header = wrapper.get('header')

    expect(header.get('img[alt=""]').attributes('src')).toContain('gs-symbol')
    const account = header.get('button[aria-label="내 정보(홍길동 · 현업자)"]')
    expect(account.attributes('aria-haspopup')).toBe('dialog')
    expect(account.get('.x-icon').attributes('data-icon')).toBe('user-02')

    await header.get('button[aria-label="로그아웃"]').trigger('click')
    expect(getSession().logout).toHaveBeenCalled()
  })

  // S15P31A406-417: 내 정보는 GSC X 사용자 정보 샘플처럼 읽기 전용 폼 창으로 엽니다.
  it('내 정보를 누르면 사용자 정보 창을 열고, 닫기로 닫는다', async () => {
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }))
    getSession().info.value = {
      memberId: '11',
      name: '홍길동',
      email: 'developer@example.invalid',
      employeeNo: 'TEST-001',
      department: 'SSAFY 프로젝트',
      identityProvider: 'DEV',
      roles: ['DEVELOPER'],
      expiresAt: Date.now() + 900000,
    }
    const wrapper = await mountAt('/apps')

    await wrapper.get('header button.app-gnb__account').trigger('click')
    await flushPromises()
    const dialog = document.body.querySelector<HTMLElement>('[role="dialog"]')
    expect(dialog?.textContent).toContain('사용자 정보')
    const value = (testId: string) =>
      dialog?.querySelector<HTMLInputElement>(`[data-testid="${testId}"]`)?.value
    expect(value('employee-number')).toBe('TEST-001')
    expect(value('department')).toBe('SSAFY 프로젝트')
    expect(value('account-type')).toBe('Microsoft 개발용 계정')
    expect(dialog?.querySelector('input:not([readonly])')).toBeNull()
    expect(dialog?.textContent).not.toContain('저장')

    const close = [...dialog!.querySelectorAll('button')].find(
      (button) => button.textContent?.trim() === '닫기',
    )
    close?.click()
    await flushPromises()
    expect(document.body.querySelector('[role="dialog"]')).toBeNull()
  })

  // S15P31A406-388: 로고는 운영 관리 헤더와 같이 바탕 없이 두고, 관리자도 운영 관리가 아닌 앱 스토어로 보냅니다.
  it('로고는 바탕 없이 배포 포털의 앱 스토어로 간다', async () => {
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }))
    signInAs(['ADMIN'])
    const wrapper = await mountAt('/settings/ai-connections')
    const brand = wrapper.get('header a.app-gnb__brand')

    expect(brand.attributes('href')).toBe('/apps')
    expect(brand.get('img[alt=""]').classes()).toContain('app-gnb__logo')
    expect(brand.find('span.app-gnb__logo').exists()).toBe(false)
  })

  it('관리자에게 헤더 오른쪽에 운영 관리 전환 버튼을 보여 준다', async () => {
    vi.stubEnv('VITE_OPS_URL', 'https://ops.example.invalid')
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }))
    signInAs(['ADMIN'])
    const wrapper = await mountAt('/apps')
    const button = wrapper.get('header [data-testid="switch-portal"]')

    expect(button.attributes('href')).toBe('https://ops.example.invalid/services')
    expect(button.attributes('aria-label')).toBe('운영 관리로 전환')
  })

  // S15P31A406-497: 오른쪽 버튼은 넓은 화면에서도 모바일과 같이 아이콘만 두고, 이름은 aria-label과 팝오버로 알려 준다
  it('헤더 오른쪽 버튼은 글자 없이 같은 크기의 아이콘만 두고 aria-label을 단다(브라우저 기본 툴팁은 두지 않음)', async () => {
    vi.stubEnv('VITE_OPS_URL', 'https://ops.example.invalid')
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }))
    signInAs(['ADMIN'])
    const wrapper = await mountAt('/apps')
    const buttons = wrapper.get('header .app-gnb__end').findAll(':scope > a, :scope > button')

    expect(buttons.map((button) => button.attributes('aria-label'))).toEqual([
      '시작 안내',
      '운영 관리로 전환',
      '알림',
      '내 정보(홍길동 · 관리자)',
      '로그아웃',
    ])
    for (const button of buttons) {
      expect(button.attributes('title')).toBeUndefined()
      expect(button.text()).toBe('')
      // 모든 버튼은 같은 아이콘 버튼 모양이고, 아이콘은 바탕 없이 같은 크기로 바로 둡니다.
      expect(button.classes()).toContain('app-gnb__item')
      expect(button.get('.x-icon').attributes('style')).toContain('--x-size-icon-sm-md')
    }
  })

  // S15P31A406-497: 상단 메뉴 버튼도 왼쪽 메뉴와 같은 팝오버를 폭과 관계없이 아래로 띄운다
  it('헤더 오른쪽 버튼은 호버 · 포커스하면 버튼 이름을 아래쪽 팝오버로 띄운다', async () => {
    vi.stubEnv('VITE_OPS_URL', 'https://ops.example.invalid')
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 4 }))
    signInAs(['ADMIN'])
    const wrapper = await mountAt('/apps', { attachTo: document.body })
    const buttons = wrapper.get('header .app-gnb__end').findAll(':scope > a, :scope > button')
    const popoverOf = (button: (typeof buttons)[number]) =>
      document.getElementById(button.attributes('aria-describedby')!)!

    expect(buttons.map((button) => popoverOf(button).textContent?.trim())).toEqual([
      '시작 안내',
      '운영 관리로 전환',
      '알림, 읽지 않은 알림 4개',
      '내 정보(홍길동 · 관리자)',
      '로그아웃',
    ])
    for (const button of buttons) {
      const popover = popoverOf(button)
      expect(popover.getAttribute('role')).toBe('tooltip')
      // 오른쪽 끝 버튼에서도 화면 밖으로 넘치지 않게 팝오버 오른쪽 끝을 버튼에 맞춥니다.
      expect(popover.classList).toContain('x-tooltip-float--bottom-end')
      expect(popover.style.display).toBe('none')
      await button.trigger('mouseenter')
      expect(popover.style.display).toBe('')
      await button.trigger('mouseleave')
      expect(popover.style.display).toBe('none')
      await button.trigger('focusin')
      expect(popover.style.display).toBe('')
      await button.trigger('focusout')
      expect(popover.style.display).toBe('none')
    }
  })

  it.each([
    ['현업자', ['DEVELOPER'], 'https://ops.example.invalid'],
    ['승인자', ['REVIEWER'], 'https://ops.example.invalid'],
    ['운영 관리 주소가 없는 관리자', ['ADMIN'], ''],
  ])('%s에게는 전환 버튼을 보여 주지 않는다', async (_who, roles, opsUrl) => {
    vi.stubEnv('VITE_OPS_URL', opsUrl)
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }))
    signInAs(roles)
    const wrapper = await mountAt('/apps')

    expect(wrapper.find('header [data-testid="switch-portal"]').exists()).toBe(false)
  })

  it('내 정보도 헤더 안에서 보여 준다', async () => {
    vi.stubEnv('VITE_OPS_URL', 'https://ops.example.invalid')
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }))
    signInAs(['ADMIN'])
    const wrapper = await mountAt('/account')

    expect(wrapper.find('header [data-testid="switch-portal"]').exists()).toBe(true)
    expect(wrapper.get('main h1').text()).toBe('내 정보')
    expect(wrapper.get<HTMLInputElement>('main [data-testid="account-type"]').element.value).toBe(
      'Microsoft 계정',
    )
    expect(wrapper.text()).not.toContain('로그인되었습니다')
  })

  it('읽지 않은 알림 수를 알림 버튼에 표시한다', async () => {
    const fetch = stubFetch(() =>
      jsonResponse(200, { data: [notification(1)], page: 1, totalCount: 1, unreadCount: 3 }),
    )
    const wrapper = await mountAt('/apps')

    expect(bell(wrapper).attributes('aria-label')).toBe('알림, 읽지 않은 알림 3개')
    expect(bell(wrapper).text()).toBe('3')
    const [, init] = fetch.mock.calls.find(([url]) =>
      String(url).startsWith('/api/v1/notifications'),
    )!
    expect(new Headers(init?.headers).get('Authorization')).toBe('Bearer test-access-token')
  })

  it('100개가 넘으면 99+로 줄여 표시하고, 없으면 배지를 숨긴다', async () => {
    let unread = 150
    stubFetch(() => jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: unread }))
    const wrapper = await mountAt('/apps')
    expect(bell(wrapper).text()).toBe('99+')

    unread = 0
    await router.push('/settings/ai-connections')
    await flushPromises()
    expect(bell(wrapper).attributes('aria-label')).toBe('알림')
    expect(bell(wrapper).text()).toBe('')
  })

  it.each([
    ['운영 관리 백엔드가 없음(503)', () => new Response('no healthy upstream', { status: 503 })],
    ['다른 서버의 응답', () => jsonResponse(200, { data: { projectId: 1 } })],
    [
      '토큰 거절(401)',
      () => jsonResponse(401, { error: { code: 'ERR-COMMON-02', message: '로그인' } }),
    ],
  ])('알림 API가 실패하면(%s) 알림 버튼을 숨기고 로그인은 유지한다', async (_, respond) => {
    stubFetch(respond)
    const wrapper = await mountAt('/apps')

    expect(bell(wrapper).exists()).toBe(false)
    expect(wrapper.find('header button.app-gnb__account').exists()).toBe(true)
    expect(getSession().invalidate).not.toHaveBeenCalled()
  })

  it('알림 서버에 연결하지 못해도 알림 버튼만 숨긴다', async () => {
    stubFetch(() => {
      throw new TypeError('network')
    })
    const wrapper = await mountAt('/apps')

    expect(bell(wrapper).exists()).toBe(false)
  })
})

describe('알림 화면', () => {
  it('내 알림을 보여 주고, 하나를 누르면 읽음으로 바꾼다', async () => {
    const items = [notification(1), notification(2, { checkedAt: '2026-10-27T10:00:00+09:00' })]
    const fetch = stubFetch((url, init) => {
      if (init?.method === 'PATCH') {
        items[0] = { ...items[0]!, checkedAt: '2026-10-27T11:00:00+09:00' }
        return new Response(null, { status: 204 })
      }
      const unreadCount = items.filter((item) => item.checkedAt === null).length
      return jsonResponse(200, { data: items, page: 1, totalCount: 2, unreadCount })
    })
    const wrapper = await mountAt('/notifications')

    expect(document.title).toBe('알림 | GSCode 배포 포털')
    expect(wrapper.text()).toContain('읽지 않은 알림 1개')
    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0]!.text()).toContain('안 읽음')
    expect(rows[0]!.text()).toContain('10.27 09:30')

    await rows[0]!.get('button').trigger('click')
    await flushPromises()
    expect(fetch).toHaveBeenCalledWith(
      '/api/v1/notifications/1/read',
      expect.objectContaining({ method: 'PATCH' }),
    )
    // 운영 관리 경로(/services/3)는 포털 화면이 아니므로 이동하지 않습니다.
    expect(router.currentRoute.value.name).toBe('notifications')
    expect(wrapper.text()).toContain('읽지 않은 알림 0개')
    expect(bell(wrapper).attributes('aria-label')).toBe('알림')
  })

  it('포털 화면을 가리키는 알림은 누르면 그 화면으로 간다', async () => {
    stubFetch((url, init) =>
      init?.method === 'PATCH'
        ? new Response(null, { status: 204 })
        : jsonResponse(200, {
            data: [notification(5, { url: '/apps' })],
            page: 1,
            totalCount: 1,
            unreadCount: 1,
          }),
    )
    const wrapper = await mountAt('/notifications')

    await wrapper.get('tbody tr button').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/apps')
  })

  it('모두 읽음을 누르면 전체 읽음 API를 부른다', async () => {
    const fetch = stubFetch((url, init) =>
      init?.method === 'PATCH'
        ? new Response(null, { status: 204 })
        : jsonResponse(200, { data: [notification(1)], page: 1, totalCount: 1, unreadCount: 1 }),
    )
    const wrapper = await mountAt('/notifications')

    const button = wrapper.findAll('button').find((each) => each.text() === '모두 읽음')!
    await button.trigger('click')
    await flushPromises()
    expect(fetch).toHaveBeenCalledWith(
      '/api/v1/notifications/read-all',
      expect.objectContaining({ method: 'PATCH' }),
    )
  })

  it('읽지 않음 필터는 unreadOnly=true로 다시 부른다', async () => {
    const fetch = stubFetch(() =>
      jsonResponse(200, { data: [], page: 1, totalCount: 0, unreadCount: 0 }),
    )
    const wrapper = await mountAt('/notifications')

    const filter = wrapper.findAll('button').find((each) => each.text() === '읽지 않음')!
    await filter.trigger('click')
    await flushPromises()
    expect(fetch).toHaveBeenCalledWith(
      '/api/v1/notifications?unreadOnly=true&page=1&size=20',
      expect.anything(),
    )
    expect(wrapper.text()).toContain('읽지 않은 알림이 없습니다.')
  })

  it('알림을 불러오지 못하면 안내를 보여 준다', async () => {
    stubFetch(() => new Response(null, { status: 503 }))
    const wrapper = await mountAt('/notifications')

    expect(wrapper.get('[role="alert"]').text()).toContain('알림을 불러오지 못했습니다')
  })
})
