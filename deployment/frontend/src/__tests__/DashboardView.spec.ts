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
    type: 'STATIC_WEBSITE',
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
  project({
    projectId: 3,
    name: '확인 중 앱',
    type: 'FE_BE_DB',
    devDeployed: true,
    devServiceUrl: 'https://check.dev.gscode.co.kr',
  }),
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
  it('상태별 개수와 앱마다 단계 · 분류 배지를 이름 위에 보여 준다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    const tiles = wrapper.findAll('[aria-pressed]').map((tile) => tile.text())
    expect(tiles).toEqual(['전체5', '만드는 중3', '승인 대기1', '운영 중1'])

    const item = row(wrapper, '확인 중 앱')
    const [badges, name] = item.findAll('li > div:first-child > *')
    expect(badges!.text()).toBe('확인용 배포 완료대시보드')
    const [stage, category] = badges!.findAll('[data-slot="badge"]')
    expect(stage!.text()).toBe('확인용 배포 완료')
    expect(category!.text()).toBe('대시보드')
    expect(category!.classes()).toEqual(expect.arrayContaining(['bg-secondary', 'h-[26px]']))
    expect(name!.text()).toBe('확인 중 앱')
    expect(name!.attributes('href')).toBe('/apps/3')
    expect(row(wrapper, '운영 앱').find('a[href="/projects/5/dev-deploy"]').text()).toBe('업데이트')
  })

  it('행에 서비스 주소를 글자로 보여 주지 않는다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    expect(wrapper.find('ul').text()).not.toContain('gscode.co.kr')
  })

  it('공개된 앱은 공개 주소를 새 탭으로 연다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    const open = row(wrapper, '운영 앱').find('a[target="_blank"]')
    expect(open.attributes('href')).toBe('https://op.gscode.co.kr')
    expect(open.attributes('rel')).toBe('noopener noreferrer')
    expect(open.text()).toBe('대시보드 접속하기(새 탭에서 열림)')
  })

  it('업데이트 승인 대기 중인 공개 앱도 공개 주소로 연다', async () => {
    const wrapper = await mountView(
      dashboardOf([
        project({
          name: '업데이트 대기 앱',
          type: 'FE_BE',
          status: 'OPERATING',
          stage: 'PENDING_REVIEW',
          devDeployed: true,
          serviceUrl: 'https://update.gscode.co.kr',
        }),
      ]),
    )

    const open = row(wrapper, '업데이트 대기 앱').find('a[target="_blank"]')
    expect(open.attributes('href')).toBe('https://update.gscode.co.kr')
    expect(open.text()).toBe('웹앱 접속하기(새 탭에서 열림)')
  })

  it('공개 전이면 확인용 주소를 확인용이라고 밝혀 새 탭으로 연다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    const open = row(wrapper, '확인 중 앱').find('a[target="_blank"]')
    expect(open.attributes('href')).toBe('https://check.dev.gscode.co.kr')
    expect(open.attributes('rel')).toBe('noopener noreferrer')
    expect(open.text()).toBe('확인용 웹앱 접속하기(새 탭에서 열림)')
    expect(row(wrapper, '심사 중 앱').find('a[target="_blank"]').text()).toBe(
      '확인용 대시보드 접속하기(새 탭에서 열림)',
    )
  })

  it('확인용 배포 전이면 접속 버튼을 누를 수 없고 이유를 알린다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    for (const name of ['저장소 없는 앱', '배포 전 앱']) {
      const item = row(wrapper, name)
      expect(item.find('a[target="_blank"]').exists()).toBe(false)
      const button = item.find('button')
      expect(button.text()).toBe('대시보드 접속하기')
      expect(button.attributes('aria-disabled')).toBe('true')
      // 이유는 행에 글자로 두지 않고 툴팁과 화면 낭독기용 버튼 설명으로만 전합니다.
      const note = item.find(`[id="${button.attributes('aria-describedby')}"]`)
      expect(note.text()).toBe('확인용 배포 전입니다')
      expect(note.classes()).toContain('sr-only')
    }
  })

  it('중지된 앱은 확인용 배포가 있어도 접속 버튼을 누를 수 없다', async () => {
    const wrapper = await mountView(
      dashboardOf([
        project({ name: '중지 앱', status: 'STOPPED', stage: 'STOPPED', devDeployed: true }),
      ]),
    )

    const item = row(wrapper, '중지 앱')
    expect(item.find('a[target="_blank"]').exists()).toBe(false)
    const button = item.find('button')
    expect(button.attributes('aria-disabled')).toBe('true')
    expect(item.find(`[id="${button.attributes('aria-describedby')}"]`).text()).toBe(
      '중지된 앱입니다',
    )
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

    expect(document.body.textContent).toContain('AI와 대화하며 새 앱을 기획하세요')
    expect(document.body.textContent).toContain('설치 폴더 주소')
    expect(document.querySelector('a[href="/projects/new"]')).toBeNull()
    const copy = document.querySelector<HTMLButtonElement>(
      'button[aria-label="기획 시작 문구 복사"]',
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
