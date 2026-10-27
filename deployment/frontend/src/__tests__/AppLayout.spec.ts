// 메뉴 강조는 로그인 회원과 화면이 받은 프로젝트로 정해집니다. 회원 ID는 테스트마다 바꿉니다.
// 배포 앱 목록·내부 앱 전환은 AppViewerView.spec.ts에서 실제 레이아웃과 함께 확인합니다.
vi.mock('@/components/layout/AppNavigation.vue', () => ({ default: { template: '<div />' } }))
vi.mock('@/auth/runtime', async () => {
  const { ref } = await import('vue')
  const session = {
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: () => {},
    logout: async () => {},
    info: ref<Record<string, unknown> | null>(null),
    busy: ref(false),
    error: ref(''),
  }
  return { getSession: () => session }
})

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { getSession } from '@/auth/runtime'

import type { ProjectDetail } from '../api/project'
import App from '../App.vue'
import router from '../router'

const PROJECT: ProjectDetail = {
  projectId: 3,
  name: '판매량 대시보드',
  domain: 'sales-dashboard',
  type: 'STATIC_WEBSITE',
  category: 'DASHBOARD',
  description: '지역별 판매량',
  status: 'OPERATING',
  owner: { memberId: 11, name: '홍길동' },
  template: { templateId: 1, name: 'frontend' },
  dataSources: [],
  repoUrl: 'gscode/sales-dashboard',
  repoWebUrl: 'https://gitlab.example.com/gscode/sales-dashboard',
  repoCloneUrl: 'https://gitlab.example.com/gscode/sales-dashboard.git',
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  devServiceUrl: 'https://sales-dashboard.dev.gscode.co.kr',
  deployImageName: null,
  developImageName: null,
  pendingPublishRequest: null,
  latestDevDeployment: null,
  latestReview: null,
  thumbnailUrl: null,
  favorite: false,
  thumbnailCaptureEnabled: false,
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function signIn(memberId: string, roles = ['DEVELOPER']) {
  getSession().info.value = {
    memberId,
    name: '홍길동',
    email: 'developer@example.invalid',
    roles,
    expiresAt: Date.now() + 900000,
  }
}

const wrappers: VueWrapper[] = []
beforeEach(() => signIn('11'))
afterEach(() => {
  wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  vi.unstubAllGlobals()
})

async function mountAt(path: string) {
  await router.push(path)
  await router.isReady()
  const wrapper = mount(App, { global: { plugins: [router] } })
  wrappers.push(wrapper)
  await flushPromises()
  return wrapper
}

/** 주 메뉴의 메뉴 이름 */
function menus(wrapper: VueWrapper): string[] {
  return wrapper.findAll('nav[aria-label="주 메뉴"] a').map((link) => link.text())
}

/** 주 메뉴에서 현재 위치로 표시된 메뉴 이름 */
function currentMenus(wrapper: VueWrapper): string[] {
  return wrapper
    .findAll('nav[aria-label="주 메뉴"] a[aria-current=page]')
    .map((link) => link.text())
}

describe('AppLayout 주 메뉴', () => {
  it('앱 제작자가 앱 상세를 보면 대시보드를 강조하고 앱 스토어는 강조하지 않는다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => jsonResponse(200, { data: PROJECT })),
    )
    const wrapper = await mountAt('/apps/3')

    expect(currentMenus(wrapper)).toEqual(['대시보드'])
  })

  it('제작자가 아니면 앱 상세에서 앱 스토어를 강조한다', async () => {
    signIn('99')
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => jsonResponse(200, { data: PROJECT })),
    )
    const wrapper = await mountAt('/apps/3')

    expect(currentMenus(wrapper)).toEqual(['앱 스토어'])
  })

  it('프로젝트를 받기 전에는 어느 메뉴도 강조하지 않고, 받으면 제작자에 맞춰 강조한다', async () => {
    let respond: (response: Response) => void = () => {}
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>((input) =>
        String(input).startsWith('/api/v1/notifications')
          ? Promise.resolve(new Response(null, { status: 503 }))
          : new Promise((resolve) => (respond = resolve)),
      ),
    )
    const wrapper = await mountAt('/apps/3')
    expect(currentMenus(wrapper)).toEqual([])

    respond(jsonResponse(200, { data: PROJECT }))
    await flushPromises()
    expect(currentMenus(wrapper)).toEqual(['대시보드'])
  })

  it('앱을 찾지 못하면 앱 스토어를 강조한다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () =>
        jsonResponse(404, { error: { code: 'ERR-PROJ-01', message: '없습니다.' } }),
      ),
    )
    const wrapper = await mountAt('/apps/3')

    expect(currentMenus(wrapper)).toEqual(['앱 스토어'])
  })

  it('제작자의 앱 상세에서 앱 스토어로 옮기면 앱 스토어를 강조한다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async (input) =>
        String(input).startsWith('/api/v1/projects?')
          ? jsonResponse(200, { data: [], page: 1, totalCount: 0 })
          : jsonResponse(200, { data: PROJECT }),
      ),
    )
    const wrapper = await mountAt('/apps/3')
    expect(currentMenus(wrapper)).toEqual(['대시보드'])

    await router.push('/apps')
    await flushPromises()
    expect(currentMenus(wrapper)).toEqual(['앱 스토어'])
  })

  // S15P31A406-294: 가로 메뉴(md 미만)는 가로 스크롤 대신 아이콘만 보여 준다
  it('주 메뉴는 md 미만에서 글자를 sr-only로 숨기고 툴팁으로 이름을 알려 준다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => jsonResponse(200, { data: [], page: 1, totalCount: 0 })),
    )
    const wrapper = await mountAt('/apps')
    const links = wrapper.get('nav[aria-label="주 메뉴"]').findAll('a')

    expect(links.map((link) => link.attributes('title'))).toEqual([
      '대시보드',
      '앱 스토어',
      'AI 도구 연결',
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
    expect(current.text()).toBe('앱 스토어')
    expect(current.classes()).toContain('bg-sidebar-accent')
    // 관리 메뉴가 없으면 「더 보기」도 두지 않습니다.
    expect(wrapper.find('nav button[title="더 보기"]').exists()).toBe(false)
  })

  describe('앱 관리', () => {
    const ADMIN_PROJECT = {
      projectId: 3,
      name: '판매량 대시보드',
      domain: 'sales-dashboard',
      category: 'DASHBOARD',
      status: 'OPERATING',
      stage: 'OPERATING',
      devDeployed: true,
      owner: { memberId: 11, name: '홍길동' },
      createdAt: '2026-10-01T09:00:00+09:00',
      updatedAt: '2026-10-20T14:05:00+09:00',
    }

    beforeEach(() => {
      vi.stubGlobal(
        'fetch',
        vi.fn<typeof fetch>(async (input) => {
          const url = String(input)
          if (url.startsWith('/api/v1/admin/projects')) {
            return jsonResponse(200, { data: [ADMIN_PROJECT], page: 1, totalCount: 1 })
          }
          if (url.startsWith('/api/v1/projects?')) {
            return jsonResponse(200, { data: [], page: 1, totalCount: 0 })
          }
          return jsonResponse(200, { data: PROJECT })
        }),
      )
    })

    it('관리자에게만 설정 묶음에 앱 관리 메뉴를 보이고, 목록에서 강조한다', async () => {
      signIn('99', ['ADMIN'])
      const wrapper = await mountAt('/admin/apps')

      expect(menus(wrapper)).toContain('앱 관리')
      expect(menus(wrapper).slice(-2)).toEqual(['앱 관리', '데이터 소스'])
      // 사용자 · 역할은 운영 관리로 옮겼습니다(S15P31A406-267).
      expect(menus(wrapper)).not.toContain('사용자 · 역할')
      expect(currentMenus(wrapper)).toEqual(['앱 관리'])
      expect(document.title).toBe('앱 관리 | GSCode 배포 포털')
      expect(wrapper.find('tbody').text()).toContain('판매량 대시보드')
    })

    it.each([['DEVELOPER'], ['REVIEWER']])(
      '%s는 앱 관리 메뉴가 없고, 주소를 직접 입력해도 접근 제한 화면으로 간다',
      async (role) => {
        signIn('11', [role])
        const wrapper = await mountAt('/apps')
        expect(menus(wrapper)).not.toContain('앱 관리')

        await router.push('/admin/apps')
        await flushPromises()
        expect(router.currentRoute.value.name).toBe('forbidden')
        expect(wrapper.text()).toContain('접근 권한이 없어요')
      },
    )

    it('관리자의 앱 관리 · 데이터 소스는 md 미만에서 「더 보기」 서브 메뉴로 묶고, 현재 위치면 더 보기를 강조한다', async () => {
      signIn('99', ['ADMIN'])
      const wrapper = await mountAt('/admin/apps')
      const nav = wrapper.get('nav[aria-label="주 메뉴"]')
      for (const label of ['앱 관리', '데이터 소스']) {
        expect(nav.get(`a[title="${label}"]`).classes()).toEqual(
          expect.arrayContaining(['hidden', 'md:flex']),
        )
      }
      expect(nav.get('a[title="대시보드"]').classes()).not.toContain('hidden')

      const more = nav.get('button[title="더 보기"]')
      expect(more.attributes('aria-haspopup')).toBe('menu')
      expect(more.text()).toBe('더 보기')
      expect(more.get('span').classes()).toEqual(['sr-only'])
      expect(more.classes()).toEqual(
        expect.arrayContaining(['w-11', 'md:hidden', 'bg-sidebar-accent']),
      )

      await more.trigger('keydown', { key: 'Enter' })
      await flushPromises()
      const menu = document.querySelector<HTMLElement>('[role="menu"][aria-label="더 보기"]')!
      const items = [...menu.querySelectorAll('a[role="menuitem"]')]
      expect(items.map((item) => item.textContent?.trim())).toEqual(['앱 관리', '데이터 소스'])
      expect(items.map((item) => item.getAttribute('aria-current'))).toEqual(['page', null])

      menu.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))
      await router.push('/apps')
      await flushPromises()
      expect(nav.get('button[title="더 보기"]').classes()).not.toContain('bg-sidebar-accent')
    })

    it('관리자가 목록에서 앱 상세로 가면 위치 표시와 메뉴 강조를 앱 관리로 둔다', async () => {
      signIn('99', ['ADMIN'])
      const wrapper = await mountAt('/admin/apps')

      await wrapper.get('tbody a').trigger('click')
      await flushPromises()
      expect(router.currentRoute.value.fullPath).toBe('/apps/3')
      expect(currentMenus(wrapper)).toEqual(['앱 관리'])
      const crumb = wrapper.get('nav[aria-label="위치"] a')
      expect(crumb.text()).toBe('앱 관리')
      expect(crumb.attributes('href')).toBe('/admin/apps')
    })

    it('관리자도 앱 스토어에서 앱 상세로 가면 앱 스토어를 강조한다', async () => {
      signIn('99', ['ADMIN'])
      const wrapper = await mountAt('/apps')

      await router.push('/apps/3')
      await flushPromises()
      expect(currentMenus(wrapper)).toEqual(['앱 스토어'])
      expect(wrapper.get('nav[aria-label="위치"] a').text()).toBe('앱 스토어')
    })
  })
})
