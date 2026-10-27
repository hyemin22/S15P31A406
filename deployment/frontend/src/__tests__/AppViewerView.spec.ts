vi.mock('@/auth/runtime', async () => {
  const { ref } = await import('vue')
  const session = {
    info: ref({
      memberId: '11',
      name: '테스트 사용자',
      email: 'tester@example.invalid',
      expiresAt: Date.now() + 900000,
      roles: ['DEVELOPER'],
    }),
    busy: ref(false),
    error: ref(''),
    logout: vi.fn<() => Promise<void>>(),
    getAccessToken: () => 'never-forward-this-token',
  }
  return { getSession: () => session }
})
vi.mock('@/api/project', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/project')>()),
  getProject: vi.fn<typeof import('@/api/project').getProject>(),
  getDashboard: vi.fn<typeof import('@/api/project').getDashboard>(),
  listProjects: vi.fn<typeof import('@/api/project').listProjects>(),
}))

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import { getSession } from '@/auth/runtime'
import {
  getProject,
  getDashboard,
  listProjects,
  type ProjectDetail,
  type Dashboard,
} from '@/api/project'
import AppLayout from '@/components/layout/AppLayout.vue'
import AppViewerView from '@/views/AppViewerView.vue'

const PREVIEW: ProjectDetail = {
  projectId: 5,
  name: '매출 비교',
  domain: 'sales',
  type: 'STATIC_WEBSITE',
  category: 'DASHBOARD',
  description: null,
  status: 'DEVELOPING',
  owner: { memberId: 11, name: '제작자' },
  template: { templateId: 1, name: 'frontend' },
  dataSources: [],
  repoUrl: null,
  repoWebUrl: null,
  repoCloneUrl: null,
  serviceUrl: 'https://sales.gscode.co.kr',
  devServiceUrl: 'https://sales.dev.gscode.co.kr',
  deployImageName: null,
  developImageName: 'registry/apps/sales@sha256:test',
  pendingPublishRequest: null,
  latestDevDeployment: null,
  latestReview: null,
  thumbnailUrl: null,
}
const LIVE: ProjectDetail = {
  ...PREVIEW,
  projectId: 10,
  name: '운영 앱',
  domain: 'live',
  status: 'OPERATING',
  serviceUrl: 'https://live.gscode.co.kr',
  deployImageName: 'registry/apps/live@sha256:test',
}
function dashboard(): Dashboard {
  return {
    summary: { total: 2, developing: 2, pendingReview: 0, operating: 0, stopped: 0 },
    projects: [
      {
        ...PREVIEW,
        stage: 'DEVELOPING',
        devDeployed: true,
        latestPublishRequest: null,
        createdAt: '',
        updatedAt: '',
      },
      {
        ...PREVIEW,
        projectId: 6,
        name: '미배포 앱',
        stage: 'DEVELOPING',
        devDeployed: false,
        latestPublishRequest: null,
        createdAt: '',
        updatedAt: '',
      },
    ],
  }
}
const wrappers: VueWrapper[] = []
beforeEach(() => {
  vi.clearAllMocks()
  sessionStorage.clear()
  getSession().info.value = {
    memberId: '11',
    name: '테스트 사용자',
    email: 'tester@example.invalid',
    expiresAt: Date.now() + 900000,
    roles: ['DEVELOPER'],
  }
  vi.mocked(getProject).mockImplementation(async (id) => (id === 10 ? LIVE : PREVIEW))
  vi.mocked(getDashboard).mockResolvedValue(dashboard())
  vi.mocked(listProjects).mockResolvedValue({
    data: [{ ...LIVE, createdAt: '', updatedAt: '', lastPublishedAt: null }],
    page: 1,
    totalCount: 1,
  })
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => new Response(null, { status: 503 })),
  )
})
afterEach(() => {
  wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  vi.useRealTimers()
  vi.unstubAllGlobals()
})
async function open(path = '/apps/5/view?environment=preview') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/',
        component: AppLayout,
        children: [
          {
            path: 'apps/:projectId/view',
            name: 'app-viewer',
            component: AppViewerView,
            meta: { appViewer: true },
            props: (route) => ({ projectId: Number(route.params.projectId) }),
          },
        ],
      },
      { path: '/:pathMatch(.*)*', component: { template: '<div />' } },
    ],
  })
  await router.push(path)
  const wrapper = mount(
    { template: '<RouterView />' },
    { attachTo: document.body, global: { plugins: [router] } },
  )
  wrappers.push(wrapper)
  await flushPromises()
  return { wrapper, router }
}

describe('포털 안의 앱 보기', () => {
  it('iframe 연결이 끝나지 않으면 무한 대기 대신 재시도와 직접 열기를 안내한다', async () => {
    vi.useFakeTimers()
    const { wrapper } = await open()
    await vi.advanceTimersByTimeAsync(20_000)
    expect(wrapper.get('[role="alert"]').text()).toContain('앱 연결이 지연되고 있어요')
    expect(wrapper.find('iframe').exists()).toBe(false)
    expect(wrapper.get('a[target="_blank"]').attributes('href')).toContain('sales.dev.gscode')
    expect(wrapper.findAll('button').some((button) => button.text() === '다시 시도')).toBe(true)
  })

  it('기존 헤더·사이드바를 유지하고 운영 앱과 내 확인용 앱을 표시한다', async () => {
    const { wrapper } = await open()
    expect(wrapper.get('header a').text()).toContain('GSCode')
    const nav = wrapper.get('nav[aria-label="주 메뉴"]')
    expect(nav.text()).toContain('대시보드')
    expect(nav.text()).toContain('AI 도구 연결')
    expect(nav.text()).toMatch(/매출 비교\s*확인용/)
    expect(nav.text()).toContain('운영 앱')
    expect(nav.text()).not.toContain('미배포 앱')
    expect(wrapper.get('iframe').attributes('src')).toBe(PREVIEW.devServiceUrl + '/')
    expect(wrapper.get('iframe').attributes('sandbox')).not.toContain('allow-top-navigation')
    expect(wrapper.html()).not.toContain('never-forward-this-token')
  })

  it('좁은 화면에서는 배포된 앱을 제목 없이 주 메뉴처럼 가로로 늘어놓는다', async () => {
    const { wrapper } = await open()
    const section = wrapper.get('nav section[aria-label="배포된 앱"]')
    // md 미만: 위 테두리 대신 좌우 구분선, 세로 스크롤 상자 대신 주 메뉴의 가로 스크롤을 따릅니다.
    expect(section.classes()).toEqual(expect.arrayContaining(['flex', 'border-x', 'md:block']))
    expect(section.classes()).toEqual(expect.arrayContaining(['md:border-x-0', 'md:border-t']))
    expect(section.classes()).not.toContain('border-t')
    expect(section.get('h2').classes()).toEqual(expect.arrayContaining(['hidden', 'md:block']))
    const list = section.get('a').element.parentElement!
    expect(list.className).toContain('md:flex-col')
    expect(list.className).toContain('md:max-h-80')
    expect(list.classList).not.toContain('flex-col')
    const link = section.get('a')
    expect(link.classes()).toEqual(expect.arrayContaining(['h-11', 'shrink-0', 'md:h-auto']))
    expect(link.get('span').classes()).toEqual(expect.arrayContaining(['max-w-40', 'truncate']))
  })

  it('사이드바 앱을 누르면 포털 안에서 전환하고 운영 주소를 표시한다', async () => {
    const { wrapper, router } = await open()
    await wrapper.get('nav a[href="/apps/10/view?environment=live"]').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('app-viewer')
    expect(wrapper.get('iframe').attributes('src')).toBe(LIVE.serviceUrl + '/')
    expect(wrapper.get('nav a[aria-current="page"]').text()).toContain('운영 앱')
    expect(wrapper.get('header a').text()).toContain('GSCode')
  })

  it('다른 제작자의 확인용 주소나 미배포 운영 주소는 iframe을 만들지 않는다', async () => {
    getSession().info.value = {
      memberId: '99',
      name: '다른 사용자',
      email: 'tester@example.invalid',
      expiresAt: Date.now() + 900000,
      roles: ['DEVELOPER'],
    }
    const { wrapper, router } = await open()
    expect(wrapper.find('iframe').exists()).toBe(false)
    expect(wrapper.get('[role=alert]').text()).toContain('담당자')
    await router.push('/apps/5/view?environment=live')
    await flushPromises()
    expect(wrapper.find('iframe').exists()).toBe(false)
    expect(wrapper.get('[role=alert]').text()).toContain('배포 상태')
  })

  it('권한 있는 승인자는 확인용 앱을 직접 열 수 있다', async () => {
    getSession().info.value = {
      memberId: '99',
      name: '승인자',
      email: 'tester@example.invalid',
      expiresAt: Date.now() + 900000,
      roles: ['REVIEWER'],
    }
    const { wrapper } = await open()
    expect(wrapper.get('iframe').attributes('src')).toBe(PREVIEW.devServiceUrl + '/')
  })

  it('새로 들어온 앱 상태가 이전의 늦은 조회 응답으로 바뀌지 않는다', async () => {
    let resolve: (value: ProjectDetail) => void = () => {}
    vi.mocked(getProject).mockImplementationOnce(
      () =>
        new Promise((done) => {
          resolve = done
        }),
    )
    const { wrapper, router } = await open()
    await router.push('/apps/10/view?environment=live')
    await flushPromises()
    resolve(PREVIEW)
    await flushPromises()
    expect(wrapper.get('iframe').attributes('src')).toBe(LIVE.serviceUrl + '/')
  })

  it('다른 출처의 메시지는 무시하고 현재 iframe의 접근 거절만 표시한다', async () => {
    const { wrapper } = await open()
    const frame = wrapper.get('iframe').element as HTMLIFrameElement
    const send = (origin: string) =>
      window.dispatchEvent(
        new MessageEvent('message', {
          origin,
          source: frame.contentWindow,
          data: { type: 'gscode:app-status', status: 403 },
        }),
      )
    send('https://other.gscode.co.kr')
    await flushPromises()
    expect(wrapper.find('[role=alert]').exists()).toBe(false)
    send('https://sales.dev.gscode.co.kr')
    await flushPromises()
    expect(wrapper.get('[role=alert]').text()).toContain('권한')
    expect(wrapper.find('iframe').exists()).toBe(false)
    expect(wrapper.get('nav').text()).toContain('대시보드')
  })

  it('공개 앱의 다음 페이지도 사이드바에 표시하고 중지 앱은 제외한다', async () => {
    vi.mocked(listProjects)
      .mockResolvedValueOnce({
        data: [{ ...LIVE, createdAt: '', updatedAt: '', lastPublishedAt: null }],
        page: 1,
        totalCount: 101,
      })
      .mockResolvedValueOnce({
        data: [
          {
            ...LIVE,
            projectId: 12,
            name: '다음 페이지 앱',
            createdAt: '',
            updatedAt: '',
            lastPublishedAt: null,
          },
        ],
        page: 2,
        totalCount: 101,
      })
    const data = dashboard()
    data.projects.push({
      ...data.projects[0]!,
      projectId: 8,
      name: '중지 앱',
      status: 'STOPPED',
      stage: 'STOPPED',
    })
    vi.mocked(getDashboard).mockResolvedValue(data)
    const { wrapper } = await open()
    expect(wrapper.get('nav').text()).toContain('다음 페이지 앱')
    expect(wrapper.get('nav').text()).not.toContain('중지 앱')
    expect(listProjects).toHaveBeenCalledWith(expect.objectContaining({ page: 2 }))
  })

  it('한 목록이 실패해도 다른 목록과 페이지는 유지하고 다시 불러올 수 있다', async () => {
    vi.mocked(getDashboard).mockRejectedValueOnce(new Error('unavailable'))
    const { wrapper } = await open('/apps/10/view?environment=live')
    expect(wrapper.get('nav').text()).toContain('운영 앱')
    expect(wrapper.get('nav').text()).toContain('다시 불러오기')
    // 좁은 화면의 가로 메뉴에서도 실패 문구와 다시 불러오기를 한 줄로 둡니다.
    const failed = wrapper
      .findAll('nav section div')
      .find((div) => div.text().includes('다시 불러오기'))!
    expect(failed.classes()).toEqual(
      expect.arrayContaining(['flex', 'whitespace-nowrap', 'md:block']),
    )
    expect(wrapper.find('iframe').exists()).toBe(true)
  })
})
