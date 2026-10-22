// 이 화면 테스트는 인증된 사용자 상태에서 업무 동작을 검증합니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { memberId: '11', roles: ['DEVELOPER'] } },
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import type { Dashboard, DashboardProject } from '../api/project'
import router from '../router'
import DashboardView from '../views/DashboardView.vue'

function project(overrides: Partial<DashboardProject>): DashboardProject {
  return {
    projectId: 1,
    name: '앱',
    domain: 'app',
    category: 'DASHBOARD',
    status: 'DEVELOPING',
    stage: 'DEVELOPING',
    repoUrl: 'gscode/app',
    devDeployed: false,
    serviceUrl: 'https://app.gscode.co.kr',
    devServiceUrl: 'https://app.dev.gscode.co.kr',
    latestPublishRequest: null,
    createdAt: '2026-10-20T10:00:00+09:00',
    updatedAt: '2026-10-20T10:00:00+09:00',
    ...overrides,
  }
}

const PROJECTS: DashboardProject[] = [
  project({ projectId: 1, name: '저장소 없는 앱', repoUrl: null }),
  project({ projectId: 2, name: '배포 전 앱' }),
  project({ projectId: 3, name: '확인 중 앱', devDeployed: true }),
  project({
    projectId: 4,
    name: '심사 중 앱',
    devDeployed: true,
    stage: 'PENDING_REVIEW',
    latestPublishRequest: {
      publishRequestId: 40,
      status: 'PENDING',
      createdAt: '2026-10-20T11:00:00+09:00',
      closedAt: null,
    },
  }),
  project({
    projectId: 5,
    name: '운영 앱',
    status: 'OPERATING',
    stage: 'OPERATING',
    serviceUrl: 'https://op.gscode.co.kr',
  }),
]

function dashboardOf(projects: DashboardProject[]): Dashboard {
  const count = (stage: DashboardProject['stage']) =>
    projects.filter((item) => item.stage === stage).length
  return {
    summary: {
      total: projects.length,
      developing: count('DEVELOPING'),
      pendingReview: count('PENDING_REVIEW'),
      operating: count('OPERATING'),
      stopped: count('STOPPED'),
    },
    projects,
  }
}

async function mountView(dashboard: Dashboard) {
  vi.stubGlobal(
    'fetch',
    vi.fn<typeof fetch>(async (input) => {
      if (String(input) !== '/api/v1/dashboard/me') throw new Error(`예상하지 못한 호출: ${input}`)
      return new Response(JSON.stringify({ data: dashboard }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      })
    }),
  )
  const wrapper = mount(DashboardView, { global: { plugins: [router] }, attachTo: document.body })
  await flushPromises()
  return wrapper
}

function row(wrapper: Awaited<ReturnType<typeof mountView>>, name: string) {
  const item = wrapper.findAll('li').find((li) => li.text().includes(name))
  if (!item) throw new Error(`${name} 줄이 없습니다.`)
  return item
}

afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('DashboardView', () => {
  it('상태별 개수와 앱마다 다음 할 일을 보여 준다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    const tiles = wrapper.findAll('[aria-pressed]').map((tile) => tile.text())
    expect(tiles).toEqual(['전체5', '만드는 중3', '승인 대기1', '운영 중1'])

    expect(row(wrapper, '저장소 없는 앱').find('a[href="/projects/1/repository"]').text()).toBe(
      '저장소 연결',
    )
    expect(row(wrapper, '배포 전 앱').find('a[href="/projects/2/dev-deploy"]').text()).toBe(
      '확인용 배포',
    )
    expect(row(wrapper, '확인 중 앱').text()).toContain('확인 중')
    expect(row(wrapper, '확인 중 앱').find('a[href="/projects/3/publish"]').text()).toBe(
      '공개 요청',
    )
    expect(row(wrapper, '심사 중 앱').find('a[href="/publish-requests/40"]').text()).toBe(
      '진행 상황',
    )
    const open = row(wrapper, '운영 앱').find('a[href="https://op.gscode.co.kr"]')
    expect(open.text()).toBe('열기')
    expect(open.attributes('target')).toBe('_blank')
    expect(row(wrapper, '운영 앱').find('a[href="/projects/5/dev-deploy"]').text()).toBe('업데이트')
  })

  it('개수 칸을 누르면 그 상태의 앱만 보여 준다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    const pendingTile = wrapper.findAll('[aria-pressed]').find((b) => b.text().startsWith('승인'))!
    await pendingTile.trigger('click')

    expect(pendingTile.attributes('aria-pressed')).toBe('true')
    expect(wrapper.findAll('ul > li').map((li) => li.find('a').text())).toEqual(['심사 중 앱'])
  })

  it('보완 요청을 받은 앱은 이유를 볼 수 있게 알린다', async () => {
    const wrapper = await mountView(
      dashboardOf([
        project({
          devDeployed: true,
          latestPublishRequest: {
            publishRequestId: 9,
            status: 'CHANGE_REQUIRED',
            createdAt: '2026-10-19T10:00:00+09:00',
            closedAt: '2026-10-19T12:00:00+09:00',
          },
        }),
      ]),
    )

    expect(wrapper.text()).toContain('보완 요청을 받았습니다')
    expect(wrapper.find('a[href="/publish-requests/9"]').text()).toBe('의견 보기')
  })

  it('앱이 없으면 새 앱 만들기를 안내한다', async () => {
    const wrapper = await mountView(dashboardOf([]))

    expect(wrapper.text()).toContain('아직 만든 앱이 없습니다')
    expect(wrapper.findAll('button').filter((b) => b.text().includes('새 앱 만들기'))).toHaveLength(
      2,
    )
  })

  it('새 앱 만들기는 포털 화면 대신 Codex · Claude Code의 기획 스킬을 안내한다', async () => {
    const writeText = vi.fn<(text: string) => Promise<void>>().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    const wrapper = await mountView(dashboardOf([]))

    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('새 앱 만들기'))!
      .trigger('click')
    await flushPromises()

    expect(document.body.textContent).toContain('새 앱은 Codex · Claude Code에서 만듭니다')
    expect(document.body.textContent).toContain('claude plugin install gscode@gscode')
    expect(document.querySelector('a[href="/projects/new"]')).toBeNull()
    const copy = [...document.querySelectorAll('button')].find(
      (b) => b.textContent?.trim() === '복사',
    )!
    copy.click()
    await flushPromises()
    expect(writeText).toHaveBeenCalledWith(expect.stringContaining('GSCode 기획 스킬'))
  })

  it('앱이 5개면 새 앱 만들기를 막는다', async () => {
    const five = [1, 2, 3, 4, 5].map((id) => project({ projectId: id, name: `앱 ${id}` }))
    const wrapper = await mountView(dashboardOf(five))

    const create = wrapper.findAll('button').find((b) => b.text() === '새 앱 만들기')!
    expect(create.attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('한 사람당 5개까지')
  })
})
