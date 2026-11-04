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
// 앱 상세의 이전 버전으로 되돌리기 카드(DEP-12)는 AppRollbackSection.spec.ts에서 검증합니다. 여기서는 응답을 기다리게 둡니다.
vi.mock('@/api/rollback', () => ({ getRollbackVersions: () => new Promise(() => {}) }))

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
    employeeNo: null,
    department: null,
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
  it('앱 제작자가 앱 상세를 보면 앱 만들기를 강조하고 앱 스토어는 강조하지 않는다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(async () => jsonResponse(200, { data: PROJECT })),
    )
    const wrapper = await mountAt('/apps/3')

    expect(currentMenus(wrapper)).toEqual(['앱 만들기'])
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
    expect(currentMenus(wrapper)).toEqual(['앱 만들기'])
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
    expect(currentMenus(wrapper)).toEqual(['앱 만들기'])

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
      '앱 스토어',
      '앱 만들기',
      '문의하기',
      'AI 도구 연결',
    ])
    for (const link of links) {
      // 아이콘(x-icon)과 글자. 글자는 md 미만에서 sr-only 값으로 숨기는 클래스를 씁니다.
      expect(link.classes()).toContain('app-lnb__item')
      expect(link.find('.x-icon').exists()).toBe(true)
      const label = link.get('.app-lnb__label')
      expect(label.text()).toBe(link.attributes('title'))
    }
    const current = links.find((link) => link.attributes('aria-current') === 'page')!
    expect(current.text()).toBe('앱 스토어')
    expect(current.classes()).toContain('app-lnb__item--active')
    // 첫 그룹도 그룹 이름을 둡니다(S15P31A406-497). 현업자에게는 운영 그룹 메뉴가 없어 그룹 이름도 없습니다.
    expect(wrapper.findAll('.app-lnb__group').map((group) => group.text())).toEqual([
      '포털',
      '설정',
    ])
  })

  // 앱 관리 · 데이터 소스는 운영 관리로 옮겼습니다(S15P31A406-306). 사용자 · 역할은 S15P31A406-267에서 옮겼습니다.
  describe('관리자', () => {
    beforeEach(() => {
      vi.stubGlobal(
        'fetch',
        vi.fn<typeof fetch>(async (input) =>
          String(input).startsWith('/api/v1/projects?')
            ? jsonResponse(200, { data: [], page: 1, totalCount: 0 })
            : jsonResponse(200, { data: PROJECT }),
        ),
      )
    })

    it('관리 메뉴(앱 관리 · 데이터 소스 · 사용자 · 역할)를 두지 않는다', async () => {
      signIn('99', ['ADMIN'])
      const wrapper = await mountAt('/apps')

      expect(menus(wrapper)).toEqual([
        '앱 스토어',
        '앱 만들기',
        '문의하기',
        '배포 승인',
        'AI 도구 연결',
      ])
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
