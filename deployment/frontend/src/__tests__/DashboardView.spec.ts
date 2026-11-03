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
import { DOMWrapper, flushPromises, mount } from '@vue/test-utils'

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
    latestDevDeployment: null,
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

function dashboardOf(projects: DashboardProject[], projectLimit = 5): Dashboard {
  const count = (stage: DashboardProject['stage']) =>
    projects.filter((item) => item.stage === stage).length
  return {
    summary: {
      total: projects.length,
      projectLimit,
      developing: count('DEVELOPING'),
      pendingReview: count('PENDING_REVIEW'),
      operating: count('OPERATING'),
      stopped: count('STOPPED'),
    },
    projects,
  }
}

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

/** [responses]에는 대시보드 말고 더 부를 API의 응답을 주소별로 넣습니다. */
async function mountView(dashboard: Dashboard, responses: Record<string, () => Response> = {}) {
  vi.stubGlobal(
    'fetch',
    vi.fn<typeof fetch>(async (input) => {
      const url = String(input)
      if (url === '/api/v1/dashboard/me') return json({ data: dashboard })
      const respond = responses[url]
      if (!respond) throw new Error(`예상하지 못한 호출: ${input}`)
      return respond()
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
  // S15P31A406-363: 메뉴 이름만 「앱 만들기」로 바꾸고 북마크 호환을 위해 주소 · 라우트 이름은 그대로 둡니다.
  it('제목과 탭 제목은 「앱 만들기」이고 주소는 /dashboard 그대로다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    expect(wrapper.get('h1').text()).toBe('앱 만들기')
    const route = router.resolve({ name: 'dashboard' })
    expect(route.path).toBe('/dashboard')
    expect(route.meta.title).toBe('앱 만들기')
  })

  it('상태별 개수와 앱마다 단계 · 분류 배지를 이름 위에 보여 준다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    const tiles = wrapper.findAll('[aria-pressed]').map((tile) => tile.text())
    expect(tiles).toEqual(['전체5', '만드는 중3', '승인 대기1', '운영 중1'])

    const item = row(wrapper, '확인 중 앱')
    const [badges, name] = item.findAll('li > div:first-child > *')
    expect(badges!.text()).toBe('확인용 배포 완료대시보드')
    const [stage, category] = badges!.findAll('.x-badge')
    expect(stage!.text()).toBe('확인용 배포 완료')
    expect(category!.text()).toBe('대시보드')
    // 분류는 상태가 아니므로 단계 배지와 같은 높이의 중립 배지입니다.
    expect(category!.classes()).toEqual(
      expect.arrayContaining(['x-badge--neutral', 'x-badge--medium']),
    )
    expect(name!.text()).toBe('확인 중 앱')
    expect(name!.attributes('href')).toBe('/apps/3')
  })

  it('행에 다시 배포 · 업데이트 버튼을 두지 않는다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    expect(wrapper.find('a[href$="/dev-deploy"]').exists()).toBe(false)
    for (const name of ['확인 중 앱', '운영 앱']) {
      const labels = row(wrapper, name)
        .findAll('a, button')
        .map((el) => el.text())
      expect(labels).not.toContain('업데이트')
      expect(labels).not.toContain('다시 배포')
    }
  })

  it('행에 서비스 주소를 글자로 보여 주지 않는다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    expect(wrapper.find('ul').text()).not.toContain('gscode.co.kr')
  })

  it('공개된 앱은 포털 본문에서 연다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    const open = row(wrapper, '운영 앱').find('a[href*="/view?"]')
    expect(open.attributes('href')).toBe('/apps/5/view?environment=live')
    expect(open.attributes('target')).toBeUndefined()
    expect(open.text()).toBe('대시보드 접속하기')
  })

  it('업데이트 승인 대기 중인 공개 앱도 운영 버전으로 연다', async () => {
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

    const open = row(wrapper, '업데이트 대기 앱').find('a[href*="/view?"]')
    expect(open.attributes('href')).toBe('/apps/1/view?environment=live')
    expect(open.text()).toBe('웹앱 접속하기')
  })

  it('공개 전이면 확인용이라고 밝혀 포털 본문에서 연다', async () => {
    const wrapper = await mountView(dashboardOf(PROJECTS))

    const open = row(wrapper, '확인 중 앱').find('a[href*="/view?"]')
    expect(open.attributes('href')).toBe('/apps/3/view?environment=preview')
    expect(open.attributes('target')).toBeUndefined()
    expect(open.text()).toBe('확인용 웹앱 접속하기')
    expect(row(wrapper, '심사 중 앱').find('a[href*="/view?"]').text()).toBe(
      '확인용 대시보드 접속하기',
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

  describe('돌려받은 공개 요청의 의견 보기', () => {
    const COMMENT = '원본 데이터를 내려받는 기능을 추가해 주세요.\n엑셀 형식이면 좋겠습니다.'

    function returnedApp(status: 'CHANGE_REQUIRED' | 'REJECTED') {
      return dashboardOf([
        project({
          devDeployed: true,
          latestPublishRequest: {
            publishRequestId: 9,
            status,
            createdAt: '2026-10-19T10:00:00+09:00',
            closedAt: '2026-10-19T12:00:00+09:00',
          },
        }),
      ])
    }

    function detail(status: 'CHANGE_REQUIRED' | 'REJECTED') {
      return () => json({ data: { publishRequestId: 9, status, reviewerComment: COMMENT } })
    }

    /** 「의견 보기」를 눌러 연 창 */
    async function openComment(wrapper: Awaited<ReturnType<typeof mountView>>) {
      const button = wrapper.findAll('button').find((b) => b.text() === '의견 보기')
      if (!button) throw new Error('「의견 보기」 버튼이 없습니다.')
      expect(button.attributes('aria-haspopup')).toBe('dialog')
      await button.trigger('click')
      return new DOMWrapper(document.body).get('[role="dialog"]')
    }

    it.each([
      ['CHANGE_REQUIRED', '보완 요청', '보완 요청을 받았습니다'],
      ['REJECTED', '반려', '지난 공개 요청이 반려되었습니다'],
    ] as const)(
      '%s이면 「의견 보기」로 창을 열어 공개 요청 상세의 의견을 보여 준다',
      async (status, result, notice) => {
        const wrapper = await mountView(returnedApp(status), {
          '/api/v1/publish-requests/9': detail(status),
        })

        expect(wrapper.text()).toContain(notice)
        // 의견은 다른 화면으로 옮기지 않고 창으로 봅니다.
        expect(wrapper.find('a[href="/publish-requests/9"]').exists()).toBe(false)

        const dialog = await openComment(wrapper)
        expect(dialog.get('[role="status"]').text()).toBe('의견을 불러오는 중입니다.')
        await flushPromises()

        expect(dialog.get('h2').text()).toBe('공개 심사 의견')
        const details = dialog.findAll('dd')
        expect(details.map((dd) => dd.text())).toEqual([result, '10.19 12:00', COMMENT])
        expect(details[2]?.classes()).toContain('review__comment')
        expect(dialog.get('a[href="/publish-requests/9"]').text()).toBe('공개 요청 자세히 보기')
      },
    )

    it('의견을 받아 오지 못하면 창에 이유를 알리고 다시 시도할 수 있다', async () => {
      let fail = true
      const wrapper = await mountView(returnedApp('CHANGE_REQUIRED'), {
        '/api/v1/publish-requests/9': () =>
          fail
            ? json(
                { error: { code: 'ERR-COMMON-500', message: '잠시 후 다시 시도해 주세요.' } },
                500,
              )
            : detail('CHANGE_REQUIRED')(),
      })

      const dialog = await openComment(wrapper)
      await flushPromises()
      expect(dialog.get('[role="alert"]').text()).toBe('잠시 후 다시 시도해 주세요.')
      expect(dialog.find('dl').exists()).toBe(false)

      fail = false
      await dialog
        .findAll('button')
        .find((b) => b.text() === '다시 시도')!
        .trigger('click')
      await flushPromises()
      expect(dialog.findAll('dd').map((dd) => dd.text())).toEqual([
        '보완 요청',
        '10.19 12:00',
        COMMENT,
      ])
    })
  })

  it('앱이 없으면 새 앱 만들기를 안내한다', async () => {
    const wrapper = await mountView(dashboardOf([]))

    expect(wrapper.text()).toContain('아직 만든 앱이 없습니다')
    expect(wrapper.findAll('button').filter((b) => b.text().includes('새 앱 만들기'))).toHaveLength(
      2,
    )
  })

  it('새 앱 만들기는 설치 도우미와 기획 시작을 안내한다', async () => {
    const wrapper = await mountView(dashboardOf([]))
    await wrapper
      .findAll('button')
      .find((b) => b.text().includes('새 앱 만들기'))!
      .trigger('click')
    await flushPromises()
    expect(document.body.textContent).toContain('어떤 앱을 만들고 싶으세요?')
    expect(document.body.textContent).toContain('GSCode 설치 프로그램 다운로드')
    expect(document.querySelector('#gscode-plugin-folder')).toBeNull()
    expect(document.querySelector('a[href="/projects/new"]')).toBeNull()
  })

  it('앱이 5개면 새 앱 만들기를 막는다', async () => {
    const five = [1, 2, 3, 4, 5].map((id) => project({ projectId: id, name: `앱 ${id}` }))
    const wrapper = await mountView(dashboardOf(five))

    const create = wrapper.findAll('button').find((b) => b.text() === '새 앱 만들기')!
    expect(create.attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('앱은 5개까지 만들 수 있습니다.')
  })

  it('관리자가 정한 내 프로젝트 상한으로 새 앱 만들기를 막는다', async () => {
    const five = [1, 2, 3, 4, 5].map((id) => project({ projectId: id, name: `앱 ${id}` }))
    const raised = await mountView(dashboardOf(five, 8))
    const create = raised.findAll('button').find((b) => b.text() === '새 앱 만들기')!
    expect(create.attributes('disabled')).toBeUndefined()
    raised.unmount()

    const two = [1, 2].map((id) => project({ projectId: id, name: `앱 ${id}` }))
    const lowered = await mountView(dashboardOf(two, 2))
    const blocked = lowered.findAll('button').find((b) => b.text() === '새 앱 만들기')!
    expect(blocked.attributes('disabled')).toBeDefined()
    expect(lowered.text()).toContain('앱은 2개까지 만들 수 있습니다.')
  })
  it('최근 확인용 배포 상태를 배지 옆에 아이콘과 글로 보여 준다', async () => {
    const statuses = ['BUILDING', 'DEPLOYING', 'SUCCEEDED', 'FAILED', 'CANCELED'] as const
    const wrapper = await mountView(
      dashboardOf([
        project({ projectId: 9, name: '배포한 적 없는 앱' }),
        ...statuses.map((status, index) =>
          project({
            projectId: index + 1,
            name: `${status} 앱`,
            latestDevDeployment: { deploymentId: `${index + 1}-a`, status },
          }),
        ),
      ]),
    )

    const indicator = (name: string) => row(wrapper, name).find('[role="status"][data-status]')
    const label = (name: string) => indicator(name).text().replace(/\s+/g, ' ')
    expect(indicator('배포한 적 없는 앱').exists()).toBe(false)
    expect(label('BUILDING 앱')).toBe('확인용 배포: 빌드 중')
    expect(indicator('BUILDING 앱').find('.x-icon--spin').exists()).toBe(true)
    expect(label('DEPLOYING 앱')).toBe('확인용 배포: 반영 중')
    expect(indicator('DEPLOYING 앱').find('.x-icon--spin').exists()).toBe(true)
    expect(label('SUCCEEDED 앱')).toBe('확인용 배포: 배포 성공')
    expect(label('FAILED 앱')).toBe('확인용 배포: 배포 실패')
    expect(label('CANCELED 앱')).toBe('확인용 배포: 배포 취소됨')
    // 취소는 앱 상세 진행 단계와 같이 주의 색 경고 아이콘으로 보여 줍니다.
    expect(indicator('CANCELED 앱').classes()).toContain('x-fc--warning')
    expect(indicator('CANCELED 앱').find('.x-icon').attributes('data-icon')).toBe('alert-triangle')
    expect(indicator('CANCELED 앱').find('.x-icon').attributes('aria-hidden')).toBe('true')
    expect(indicator('FAILED 앱').find('.x-icon--spin').exists()).toBe(false)
    wrapper.unmount()
  })

  it('빌드 · 반영 중인 앱이 있는 동안만 대시보드를 다시 읽고, 화면을 떠나면 멈춘다', async () => {
    vi.useFakeTimers()
    try {
      const building = dashboardOf([
        project({
          name: '배포 중 앱',
          latestDevDeployment: { deploymentId: '1-a', status: 'BUILDING' },
        }),
      ])
      const done = dashboardOf([
        project({
          name: '배포 중 앱',
          latestDevDeployment: { deploymentId: '1-a', status: 'SUCCEEDED' },
        }),
      ])
      const responses = [building, building, done]
      const fetchMock = vi.fn<typeof fetch>(async () => json({ data: responses.shift() ?? done }))
      vi.stubGlobal('fetch', fetchMock)
      const wrapper = mount(DashboardView, {
        global: { plugins: [router] },
        attachTo: document.body,
      })
      await flushPromises()
      expect(fetchMock).toHaveBeenCalledTimes(1)

      await vi.advanceTimersByTimeAsync(3_000)
      expect(fetchMock).toHaveBeenCalledTimes(2)
      await vi.advanceTimersByTimeAsync(4_500)
      expect(fetchMock).toHaveBeenCalledTimes(3)
      expect(row(wrapper, '배포 중 앱').find('[data-status]').attributes('data-status')).toBe(
        'SUCCEEDED',
      )
      // 끝났으니 더 읽지 않습니다.
      await vi.advanceTimersByTimeAsync(60_000)
      expect(fetchMock).toHaveBeenCalledTimes(3)
      wrapper.unmount()
    } finally {
      vi.useRealTimers()
    }
  })

  it('다시 읽다가 실패해도 오류를 띄우지 않고 마지막 목록을 그대로 둔다', async () => {
    vi.useFakeTimers()
    try {
      const building = dashboardOf([
        project({
          name: '배포 중 앱',
          latestDevDeployment: { deploymentId: '1-a', status: 'BUILDING' },
        }),
      ])
      const fetchMock = vi
        .fn<typeof fetch>()
        .mockResolvedValueOnce(json({ data: building }))
        .mockResolvedValue(
          json({ error: { code: 'ERR-COMMON-01', message: '잠시 뒤 다시 시도해 주세요.' } }, 500),
        )
      vi.stubGlobal('fetch', fetchMock)
      const wrapper = mount(DashboardView, {
        global: { plugins: [router] },
        attachTo: document.body,
      })
      await flushPromises()

      await vi.advanceTimersByTimeAsync(3_000 + 4_500)
      expect(fetchMock).toHaveBeenCalledTimes(3)
      expect(wrapper.find('[role="alert"]').exists()).toBe(false)
      expect(row(wrapper, '배포 중 앱').text()).toContain('빌드 중')
      wrapper.unmount()
      await vi.advanceTimersByTimeAsync(60_000)
      expect(fetchMock).toHaveBeenCalledTimes(3)
    } finally {
      vi.useRealTimers()
    }
  })

  it('앱 만들기 화면을 받기 전에는 스켈레톤을 보여 주고, 받으면 내용으로 바꾼다', async () => {
    let respond!: (response: Response) => void
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>(() => new Promise<Response>((resolve) => (respond = resolve))),
    )
    const wrapper = mount(DashboardView, { global: { plugins: [router] }, attachTo: document.body })
    await flushPromises()

    const region = wrapper.get('[aria-busy="true"]')
    expect(region.get('[role="status"]').text()).toBe('앱 만들기 화면을 불러오는 중')
    expect(region.findAll('.x-skeleton').length).toBeGreaterThan(0)
    expect(wrapper.text()).not.toContain('아직 만든 앱이 없습니다')

    respond(json({ data: dashboardOf(PROJECTS) }))
    await flushPromises()
    expect(wrapper.find('[aria-busy="true"]').exists()).toBe(false)
    expect(wrapper.find('.x-skeleton').exists()).toBe(false)
    expect(row(wrapper, '확인 중 앱').exists()).toBe(true)
  })
})
