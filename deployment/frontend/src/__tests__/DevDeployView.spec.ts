// 이 화면 테스트는 인증된 사용자 상태에서 업무 동작을 검증합니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { roles: ['ADMIN'] } },
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import type { Branch, ProjectDetail } from '../api/project'
import router from '../router'
import DevDeployView from '../views/DevDeployView.vue'

const PROJECT: ProjectDetail = {
  projectId: 3,
  name: '판매량 대시보드',
  domain: 'sales-dashboard',
  type: 'STATIC_WEBSITE',
  category: 'DASHBOARD',
  description: null,
  template: { templateId: 1, name: 'frontend' },
  status: 'DEVELOPING',
  owner: { memberId: 11, name: '홍길동' },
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

const UNDER_REVIEW: ProjectDetail = {
  ...PROJECT,
  developImageName: 'gscode/sales-dashboard@sha256:1',
  pendingPublishRequest: {
    publishRequestId: 21,
    requesterId: 11,
    requestedAt: '2026-10-26T10:00:00+09:00',
  },
}

const MAIN: Branch = {
  name: 'main',
  isDefault: true,
  isProtected: true,
  lastCommit: {
    sha: 'a3f9c21000000000000000000000000000000000',
    shortSha: 'a3f9c21',
    title: '지역 필터 추가',
    authorName: '홍길동',
    committedAt: '2026-10-13T10:52:00+09:00',
  },
}

const FEATURE: Branch = {
  name: 'feature/region-filter',
  isDefault: false,
  isProtected: false,
  lastCommit: {
    sha: '7be01d4000000000000000000000000000000000',
    shortSha: '7be01d4',
    title: '지역 필터 시험',
    authorName: '홍길동',
    committedAt: '2026-10-12T17:20:00+09:00',
  },
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function errorResponse(status: number, code: string, message: string): Response {
  return jsonResponse(status, { error: { code, message } })
}

/** 조회는 주소마다 정해 둔 응답을, 배포 요청(POST)은 deployResponses를 차례로 돌려줍니다. 앱(projects)은 차례로 돌려줍니다. */
function fetchFor(options: {
  project?: Response
  projects?: ProjectDetail[]
  branches?: Response[]
  deploy?: Response[]
}) {
  const projects = [...(options.projects ?? [PROJECT])]
  const branches = [...(options.branches ?? [jsonResponse(200, { data: [MAIN, FEATURE] })])]
  const deploy = [...(options.deploy ?? [])]
  return vi.fn<typeof fetch>(async (input) => {
    const url = String(input)
    if (url === '/api/v1/projects/3') {
      const project = projects.length > 1 ? projects.shift()! : projects[0]!
      return options.project ?? jsonResponse(200, { data: project })
    }
    if (url === '/api/v1/projects/3/repository/branches') {
      return branches.length > 1 ? branches.shift()! : branches[0]!
    }
    if (url === '/api/v1/projects/3/deployments/dev') {
      return deploy.shift()!
    }
    throw new Error(`예상하지 못한 호출: ${url}`)
  })
}

async function mountView(fetchMock: ReturnType<typeof fetchFor>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(DevDeployView, {
    props: { projectId: 3 },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

function deployButton(wrapper: Awaited<ReturnType<typeof mountView>>) {
  const button = wrapper.findAll('button').find((b) => b.text() === '확인용 배포')
  if (!button) {
    throw new Error('확인용 배포 버튼이 없습니다.')
  }
  return button
}

afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('DevDeployView', () => {
  it('앱 이름과 브랜치·최근 커밋을 보여주고 기본 브랜치를 고른 채로 시작한다', async () => {
    const wrapper = await mountView(fetchFor({}))

    expect(wrapper.find('h1').text()).toBe('확인용 배포')
    expect(wrapper.text()).toContain('판매량 대시보드')
    expect(wrapper.text()).toContain('main · a3f9c21')
    expect(wrapper.text()).toContain('10.13 10:52 · 지역 필터 추가')
    expect(wrapper.text()).toContain('feature/region-filter · 7be01d4')
    expect((wrapper.find('#branch-main').element as HTMLInputElement).checked).toBe(true)
  })

  it('제목 위에 앱 만들기 › 앱 이름 › 확인용 배포 위치를 보여 준다', async () => {
    const wrapper = await mountView(fetchFor({}))

    const nav = wrapper.find('nav[aria-label="위치"]')
    expect(nav.findAll('a').map((link) => [link.text(), link.attributes('href')])).toEqual([
      ['앱 만들기', '/dashboard'],
      ['판매량 대시보드', '/apps/3'],
    ])
    expect(nav.text()).toBe('앱 만들기판매량 대시보드확인용 배포')
  })

  it('앱을 받기 전에는 위치 표시를 그리지 않는다', async () => {
    const wrapper = await mountView(vi.fn<typeof fetch>(() => new Promise<Response>(() => {})))

    expect(wrapper.find('nav[aria-label="위치"]').exists()).toBe(false)
  })

  it('고른 브랜치로 확인용 배포를 요청하고 시작했다고 알린다', async () => {
    const fetchMock = fetchFor({
      deploy: [jsonResponse(202, { data: { deploymentId: '3-5f0c2a7e', status: 'QUEUED' } })],
    })
    const wrapper = await mountView(fetchMock)

    await wrapper.find('#branch-feature\\/region-filter').trigger('click')
    await deployButton(wrapper).trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/v1/projects/3/deployments/dev',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({ gitRef: 'feature/region-filter' }),
      }),
    )
    expect(wrapper.text()).toContain('확인용 배포를 시작했습니다')
    expect(wrapper.text()).toContain('배포 ID 3-5f0c2a7e')
    expect(wrapper.get('a[href="/apps/3/view?environment=preview"]').text()).toBe('확인용 앱 열기')
  })

  it('공개 심사 중이면 이유를 보여 주고 확인용 배포 요청을 막는다', async () => {
    const fetchMock = fetchFor({ projects: [UNDER_REVIEW] })
    const wrapper = await mountView(fetchMock)

    expect(wrapper.find('[role=status]').text()).toBe(
      '공개 심사 중에는 확인용 배포를 할 수 없습니다. 앱 상세에서 심사를 회수하면 다시 배포할 수 있습니다.',
    )
    const button = deployButton(wrapper)
    expect(button.attributes('aria-disabled')).toBe('true')
    const noteId = button.attributes('aria-describedby')!
    expect(wrapper.find(`[id="${noteId}"]`).text()).toBe(
      '공개 심사 중에는 확인용 배포를 할 수 없습니다',
    )

    await button.trigger('click')
    await flushPromises()
    expect(fetchMock).not.toHaveBeenCalledWith(
      '/api/v1/projects/3/deployments/dev',
      expect.anything(),
    )
  })

  it('화면을 연 뒤 공개 요청을 보내 거절되면(ERR-DEP-08) 앱을 다시 불러와 심사 중이라고 알린다', async () => {
    const wrapper = await mountView(
      fetchFor({
        projects: [PROJECT, UNDER_REVIEW],
        deploy: [errorResponse(409, 'ERR-DEP-08', '공개 심사 중에는 개발 배포를 할 수 없습니다.')],
      }),
    )

    await deployButton(wrapper).trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=status]').text()).toContain(
      '공개 심사 중에는 확인용 배포를 할 수 없습니다',
    )
    expect(deployButton(wrapper).attributes('aria-disabled')).toBe('true')
  })

  it('ERR-DEP-08 뒤 앱을 다시 불러오지 못해도 서버 메시지를 보여준다', async () => {
    const wrapper = await mountView(
      fetchFor({
        project: jsonResponse(200, { data: PROJECT }),
        deploy: [errorResponse(409, 'ERR-DEP-08', '공개 심사 중에는 개발 배포를 할 수 없습니다.')],
      }),
    )

    await deployButton(wrapper).trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toBe('공개 심사 중에는 개발 배포를 할 수 없습니다.')
  })

  it('중단된 앱도 확인용 배포를 할 수 있고, 확인용 주소만 열린다고 안내한다', async () => {
    const stopped: ProjectDetail = { ...PROJECT, status: 'STOPPED', developImageName: 'old' }
    const wrapper = await mountView(
      fetchFor({
        projects: [stopped],
        deploy: [jsonResponse(202, { data: { deploymentId: '3-5f0c2a7e', status: 'QUEUED' } })],
      }),
    )

    const notice = wrapper.get('.notice-box--info')
    expect(notice.attributes('role')).toBe('status')
    expect(notice.text()).toContain('중단된 앱입니다')
    expect(notice.text()).toContain('확인용 주소만 다시 열리고 공개 주소는 닫힌 채입니다')
    expect(deployButton(wrapper).attributes('disabled')).toBeUndefined()

    await deployButton(wrapper).trigger('click')
    await flushPromises()
    expect(wrapper.text()).toContain('확인용 배포를 시작했습니다')
  })

  it('운영 관리 작업 중이라 거절되면(ERR-SVC-01) 서버 이유를 빨간 글자가 아닌 거절 안내 상자로 보여 준다', async () => {
    const message =
      '운영 관리 작업(중단·재시작·삭제 등)이 진행 중이거나 보관된 앱입니다. 작업이 끝난 뒤 다시 시도하고, 보관된 앱은 관리자에게 재시작을 요청해 주세요.'
    const wrapper = await mountView(
      fetchFor({
        projects: [{ ...PROJECT, status: 'STOPPED' }],
        deploy: [errorResponse(409, 'ERR-SVC-01', message)],
      }),
    )

    await deployButton(wrapper).trigger('click')
    await flushPromises()

    const alert = wrapper.get('[role=alert]')
    expect(alert.classes()).toContain('notice-box--error')
    expect(alert.text()).toBe(message)
    expect(wrapper.find('.x-fc--error').exists()).toBe(false)
  })

  it('고른 브랜치가 없어졌으면(ERR-DEP-02) 브랜치를 다시 불러와 기본 브랜치로 돌아간다', async () => {
    const fetchMock = fetchFor({
      branches: [jsonResponse(200, { data: [MAIN, FEATURE] }), jsonResponse(200, { data: [MAIN] })],
      deploy: [errorResponse(404, 'ERR-DEP-02', '요청한 브랜치 또는 커밋을 찾을 수 없습니다.')],
    })
    const wrapper = await mountView(fetchMock)

    await wrapper.find('#branch-feature\\/region-filter').trigger('click')
    await deployButton(wrapper).trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toBe('요청한 브랜치 또는 커밋을 찾을 수 없습니다.')
    expect(wrapper.text()).not.toContain('feature/region-filter')
    expect((wrapper.find('#branch-main').element as HTMLInputElement).checked).toBe(true)
  })

  it('저장소를 연결하지 않아 브랜치를 못 읽으면 이유를 보여주고 요청을 막는다', async () => {
    const wrapper = await mountView(
      fetchFor({
        branches: [errorResponse(409, 'ERR-REPO-03', '연결된 저장소가 없습니다.')],
      }),
    )

    expect(wrapper.find('[role=alert]').text()).toBe('연결된 저장소가 없습니다.')
    expect(deployButton(wrapper).attributes('disabled')).toBeDefined()
  })

  it('Codex 프롬프트를 복사한다', async () => {
    const writeText = vi.fn<(text: string) => Promise<void>>().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { clipboard: { writeText } })
    const wrapper = await mountView(fetchFor({}))

    const copy = wrapper.findAll('button').find((b) => b.text() === '복사')!
    await copy.trigger('click')
    await flushPromises()

    expect(writeText).toHaveBeenCalledWith(expect.stringContaining('npm run gscode:check'))
    expect(copy.text()).toBe('복사했습니다')
  })

  it('없는 앱이면 찾을 수 없다고 알린다', async () => {
    const wrapper = await mountView(
      fetchFor({
        project: errorResponse(404, 'ERR-PROJ-01', '요청한 프로젝트를 찾을 수 없습니다.'),
      }),
    )

    expect(wrapper.find('h1').text()).toBe('앱을 찾을 수 없습니다')
  })

  describe('테스트 DB 사용', () => {
    const FULLSTACK: ProjectDetail = {
      ...PROJECT,
      type: 'FE_BE',
      appDatabase: {
        enabled: false,
        available: true,
        publicDatabase: false,
        migrationDurationMs: null,
        migrationWarning: null,
      },
    }
    const NOTICE =
      '확인용 배포마다 테스트 DB를 공개 데이터로 새로 만듭니다. 지금 테스트 DB에 넣은 데이터는 지워집니다.'

    function testDbCheckbox(wrapper: Awaited<ReturnType<typeof mountView>>) {
      return wrapper.get<HTMLInputElement>('input[type=checkbox]')
    }

    it('정적 앱이나 앱 DB를 켤 수 없는 서버에서는 선택을 보여 주지 않는다', async () => {
      const wrapper = await mountView(fetchFor({}))
      expect(wrapper.text()).not.toContain('테스트 DB 사용')

      const unavailable = await mountView(
        fetchFor({
          projects: [
            { ...FULLSTACK, appDatabase: { ...FULLSTACK.appDatabase!, available: false } },
          ],
        }),
      )
      expect(unavailable.text()).not.toContain('테스트 DB 사용')
    })

    it('켜면 안내를 보여 주고 appDatabase true로 요청한다', async () => {
      const fetchMock = fetchFor({
        projects: [FULLSTACK],
        deploy: [jsonResponse(202, { data: { deploymentId: '3-5f0c2a7e', status: 'QUEUED' } })],
      })
      const wrapper = await mountView(fetchMock)
      expect(wrapper.text()).toContain('테스트 DB 사용')
      expect(wrapper.text()).not.toContain(NOTICE)

      await testDbCheckbox(wrapper).trigger('click')
      expect(wrapper.find('[role=note]').text()).toBe(NOTICE)
      await deployButton(wrapper).trigger('click')
      await flushPromises()

      expect(fetchMock).toHaveBeenLastCalledWith(
        '/api/v1/projects/3/deployments/dev',
        expect.objectContaining({ body: JSON.stringify({ gitRef: 'main', appDatabase: true }) }),
      )
    })

    it('이미 켠 앱은 켜진 채로 시작하고, 바꾸지 않으면 appDatabase를 보내지 않는다', async () => {
      const fetchMock = fetchFor({
        projects: [{ ...FULLSTACK, appDatabase: { ...FULLSTACK.appDatabase!, enabled: true } }],
        deploy: [jsonResponse(202, { data: { deploymentId: '3-5f0c2a7e', status: 'QUEUED' } })],
      })
      const wrapper = await mountView(fetchMock)
      expect(testDbCheckbox(wrapper).element.checked).toBe(true)
      expect(wrapper.find('[role=note]').text()).toBe(NOTICE)

      await deployButton(wrapper).trigger('click')
      await flushPromises()

      expect(fetchMock).toHaveBeenLastCalledWith(
        '/api/v1/projects/3/deployments/dev',
        expect.objectContaining({ body: JSON.stringify({ gitRef: 'main' }) }),
      )
    })

    it('공개 DB가 있으면 끌 수 없게 막고 이유를 보여 준다', async () => {
      const wrapper = await mountView(
        fetchFor({
          projects: [
            {
              ...FULLSTACK,
              appDatabase: { ...FULLSTACK.appDatabase!, enabled: true, publicDatabase: true },
            },
          ],
        }),
      )

      expect(testDbCheckbox(wrapper).attributes('disabled')).toBeDefined()
      expect(wrapper.find('[role=note]').text()).toContain(
        '공개 DB가 있는 앱은 테스트 DB를 끌 수 없습니다.',
      )
    })

    it('앱 DB 공간이 모자라면 서버 문구를 보여 준다', async () => {
      const wrapper = await mountView(
        fetchFor({
          projects: [FULLSTACK],
          deploy: [
            errorResponse(409, 'ERR-ADB-01', '앱 DB 공간이 부족합니다. 관리자에게 문의해 주세요.'),
          ],
        }),
      )

      await testDbCheckbox(wrapper).trigger('click')
      await deployButton(wrapper).trigger('click')
      await flushPromises()

      expect(wrapper.find('[role=alert]').text()).toBe(
        '앱 DB 공간이 부족합니다. 관리자에게 문의해 주세요.',
      )
    })
  })
})
