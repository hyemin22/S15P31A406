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

vi.mock('@/api/favorite', () => ({
  listFavorites: vi.fn<typeof import('@/api/favorite').listFavorites>(),
  addFavorite: vi.fn<typeof import('@/api/favorite').addFavorite>(),
  removeFavorite: vi.fn<typeof import('@/api/favorite').removeFavorite>(),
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
import { addFavorite, listFavorites, type FavoriteProject } from '@/api/favorite'
import { useFavorites } from '@/lib/favorites'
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
  favorite: false,
  thumbnailCaptureEnabled: false,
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
const FAVORITE: FavoriteProject = {
  projectId: 10,
  name: '운영 앱',
  domain: 'live',
  category: 'DASHBOARD',
  serviceUrl: 'https://live.gscode.co.kr',
  viewCount: 3,
  favoritedAt: '2026-10-27T10:00:00+09:00',
}
const wrappers: VueWrapper[] = []
beforeEach(() => {
  vi.clearAllMocks()
  sessionStorage.clear()
  localStorage.clear()
  // 모듈에 하나뿐인 즐겨찾기 상태를 테스트마다 비웁니다(다른 사람으로 바꾸면 비움).
  useFavorites().setFavoriteOwner('reset')
  useFavorites().setFavoriteOwner(null)
  vi.mocked(listFavorites).mockResolvedValue({ data: [FAVORITE], page: 1, totalCount: 1 })
  vi.mocked(addFavorite).mockResolvedValue()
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

  it('기존 헤더·사이드바를 유지하고 메뉴 맨 끝에 즐겨찾기와 최근 방문을 둔다', async () => {
    const { wrapper } = await open()
    expect(wrapper.get('header a').text()).toContain('GSCode')
    const nav = wrapper.get('nav[aria-label="주 메뉴"]')
    const text = nav.text()
    expect(text).toContain('대시보드')
    expect(text.indexOf('AI 도구 연결')).toBeLessThan(text.indexOf('즐겨찾기'))
    expect(text.indexOf('즐겨찾기')).toBeLessThan(text.indexOf('최근 방문'))
    const favorites = nav.get('section[aria-labelledby="nav-favorites-title"]')
    expect(favorites.text()).toContain('운영 앱')
    // 지금 연 확인용 앱을 최근 방문에 기록합니다.
    expect(nav.get('section[aria-labelledby="nav-recent-title"]').text()).toMatch(
      /매출 비교\s*확인용/,
    )
    expect(wrapper.get('iframe').attributes('src')).toBe(PREVIEW.devServiceUrl + '/')
    expect(wrapper.get('iframe').attributes('sandbox')).not.toContain('allow-top-navigation')
    expect(wrapper.html()).not.toContain('never-forward-this-token')
  })

  it('사이드바 즐겨찾기를 누르면 포털 안에서 전환하고 최근 방문 맨 앞에 둔다', async () => {
    const { wrapper, router } = await open()
    await wrapper
      .get(
        'section[aria-labelledby="nav-favorites-title"] a[href="/apps/10/view?environment=live"]',
      )
      .trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('app-viewer')
    expect(wrapper.get('iframe').attributes('src')).toBe(LIVE.serviceUrl + '/')
    expect(wrapper.get('nav a[aria-current="page"]').text()).toContain('운영 앱')
    const recent = wrapper.get('section[aria-labelledby="nav-recent-title"]')
    expect(recent.findAll('a').map((link) => link.text())).toEqual(['운영 앱', '매출 비교확인용'])
    expect(wrapper.get('header a').text()).toContain('GSCode')
  })

  it('「앱 정보」는 화면을 떠나지 않고 창으로 열며 닫아도 앱 화면을 그대로 둔다', async () => {
    vi.mocked(listProjects).mockResolvedValue({
      data: [
        {
          ...LIVE,
          description: '지역별 판매량을 봅니다.',
          createdAt: '',
          updatedAt: '',
          lastPublishedAt: '2026-10-20T15:30:00+09:00',
        },
      ],
      page: 1,
      totalCount: 1,
    })
    const { wrapper, router } = await open('/apps/10/view?environment=live')
    const frame = wrapper.get('iframe').element
    const button = wrapper.findAll('header button').find((b) => b.text() === '앱 정보')!
    expect(button.element.tagName).toBe('BUTTON')
    await button.trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.fullPath).toBe('/apps/10/view?environment=live')
    expect(listProjects).toHaveBeenCalledWith(
      expect.objectContaining({ keyword: 'live', status: ['OPERATING'] }),
    )
    const dialog = document.body.querySelector('[role="dialog"]')!
    expect(dialog.querySelector('h2')!.textContent).toBe('운영 앱')
    expect(dialog.textContent).toContain('대시보드')
    expect(dialog.textContent).toContain('제작자')
    expect(dialog.textContent).toContain('2026.10.20')
    expect(dialog.querySelector('[data-testid=app-thumbnail]')).not.toBeNull()

    const close = [...dialog.querySelectorAll('button')].find((b) => b.textContent === '닫기')!
    close.click()
    await flushPromises()
    expect(document.body.querySelector('[role="dialog"]')).toBeNull()
    expect(wrapper.get('iframe').element).toBe(frame)
    expect(router.currentRoute.value.fullPath).toBe('/apps/10/view?environment=live')
  })

  it('확인용 앱의 「앱 정보」는 공개 기록인 마지막 업데이트 일자를 빼고 보여 준다', async () => {
    const { wrapper } = await open()
    vi.mocked(listProjects).mockClear()
    await wrapper
      .findAll('header button')
      .find((b) => b.text() === '앱 정보')!
      .trigger('click')
    await flushPromises()

    const dialog = document.body.querySelector('[role="dialog"]')!
    expect(dialog.querySelector('h2')!.textContent).toBe('매출 비교')
    expect(dialog.textContent).toContain('설명이 없습니다.')
    expect(dialog.textContent).not.toContain('마지막 업데이트 일자')
    expect(listProjects).not.toHaveBeenCalled()
    expect(wrapper.find('iframe').exists()).toBe(true)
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

  it('열 수 없게 된 앱은 최근 방문에서 빼고, 일시적인 오류는 기록을 지우지 않는다', async () => {
    const { wrapper, router } = await open('/apps/10/view?environment=live')
    await router.push('/apps/5/view?environment=preview')
    await flushPromises()
    const recent = () =>
      wrapper
        .get('section[aria-labelledby="nav-recent-title"]')
        .findAll('a')
        .map((a) => a.text())
    expect(recent()).toEqual(['매출 비교확인용', '운영 앱'])

    vi.mocked(getProject).mockRejectedValueOnce(new TypeError('Failed to fetch'))
    await router.push('/apps/10/view?environment=live')
    await flushPromises()
    expect(recent()).toEqual(['매출 비교확인용', '운영 앱'])

    vi.mocked(getProject).mockResolvedValueOnce({ ...LIVE, status: 'STOPPED' })
    await router.push('/apps/10/view?environment=live&retry=1')
    await flushPromises()
    expect(wrapper.get('[role=alert]').text()).toContain('배포 상태')
    expect(recent()).toEqual(['매출 비교확인용'])
  })

  it('운영 앱 머리줄의 별표로 즐겨찾기에 더하고 사이드바를 다시 받는다', async () => {
    vi.mocked(listFavorites).mockResolvedValue({ data: [], page: 1, totalCount: 0 })
    const { wrapper } = await open('/apps/10/view?environment=live')
    expect(wrapper.get('nav').text()).toContain('앱 스토어에서 별표를 눌러 더해 보세요.')
    const star = wrapper.get('main button[aria-label="운영 앱 즐겨찾기에 추가"]')
    expect(star.attributes('aria-pressed')).toBe('false')
    vi.mocked(listFavorites).mockResolvedValue({ data: [FAVORITE], page: 1, totalCount: 1 })
    await star.trigger('click')
    await flushPromises()
    expect(addFavorite).toHaveBeenCalledWith(10)
    expect(
      wrapper.get('main button[aria-label="운영 앱 즐겨찾기 해제"]').attributes('aria-pressed'),
    ).toBe('true')
    expect(wrapper.get('section[aria-labelledby="nav-favorites-title"]').text()).toContain(
      '운영 앱',
    )
  })

  it('확인용 앱에는 별표를 두지 않는다', async () => {
    const { wrapper } = await open()
    expect(wrapper.find('main button[aria-pressed]').exists()).toBe(false)
  })

  it('즐겨찾기를 불러오지 못해도 앱과 최근 방문은 그대로 두고 다시 불러올 수 있다', async () => {
    vi.mocked(listFavorites).mockRejectedValueOnce(new Error('unavailable'))
    const { wrapper } = await open('/apps/10/view?environment=live')
    const favorites = wrapper.get('section[aria-labelledby="nav-favorites-title"]')
    expect(favorites.text()).toContain('즐겨찾기를 불러오지 못했어요.')
    expect(wrapper.get('section[aria-labelledby="nav-recent-title"]').text()).toContain('운영 앱')
    expect(wrapper.find('iframe').exists()).toBe(true)
    await favorites
      .findAll('button')
      .find((b) => b.text() === '다시 불러오기')!
      .trigger('click')
    await flushPromises()
    expect(favorites.text()).toContain('운영 앱')
    expect(favorites.text()).not.toContain('불러오지 못했어요')
  })

  it('앱을 읽고 여는 동안 본문 가운데에 스피너를 두고, iframe이 열리면 걷는다', async () => {
    let resolve!: (project: ProjectDetail) => void
    vi.mocked(getProject).mockImplementationOnce(
      () => new Promise<ProjectDetail>((done) => (resolve = done)),
    )
    const { wrapper } = await open()

    const loading = wrapper.get('[data-testid="app-loading"]')
    expect(loading.attributes('role')).toBe('status')
    expect(loading.attributes('aria-live')).toBe('polite')
    expect(loading.text()).toBe('앱을 여는 중…')
    expect(loading.get('svg').attributes('aria-hidden')).toBe('true')
    expect(loading.get('svg').classes()).toContain('motion-reduce:animate-none')
    expect(wrapper.find('iframe').exists()).toBe(false)

    resolve(PREVIEW)
    await flushPromises()
    // iframe은 스피너 아래에서 먼저 열립니다.
    const iframe = wrapper.get('iframe')
    expect(wrapper.find('[data-testid="app-loading"]').exists()).toBe(true)

    await iframe.trigger('load')
    expect(wrapper.find('[data-testid="app-loading"]').exists()).toBe(false)
    expect(wrapper.get('iframe').element).toBe(iframe.element)
  })
})
