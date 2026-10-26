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

import type { DataSource } from '../api/dataSource'
import type { ProjectDetail } from '../api/project'
import router from '../router'
import PublishRequestView from '../views/PublishRequestView.vue'

const PROJECT: ProjectDetail = {
  projectId: 3,
  name: '판매량 대시보드',
  domain: 'sales-dashboard',
  type: 'STATIC_WEBSITE',
  category: 'DASHBOARD',
  description: null,
  template: { templateId: 1, name: 'frontend' },
  status: 'OPERATING',
  owner: { memberId: 11, name: '홍길동' },
  dataSources: [
    {
      dataSourceId: 1,
      displayName: '일별 판매 실적',
      target: 'ATHENA_TABLE',
      grantedAt: '2026-09-30T10:00:00+09:00',
    },
    { dataSourceId: 2, displayName: '지역 코드', target: 'SHARED_RDBMS', grantedAt: null },
  ],
  repoUrl: 'gscode/sales-dashboard',
  repoWebUrl: 'https://gitlab.example.com/gscode/sales-dashboard',
  repoCloneUrl: 'https://gitlab.example.com/gscode/sales-dashboard.git',
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  devServiceUrl: 'https://sales-dashboard.dev.gscode.co.kr',
  deployImageName: 'gscode/sales-dashboard:1.2.0',
  developImageName: 'gscode/sales-dashboard:1.3.8',
}

/** 고를 수 있는 데이터 소스 전부(DS-01). 3은 앱에 등록하지 않았고 쓰기 권한이 있습니다. */
const DATA_SOURCES: DataSource[] = [
  {
    dataSourceId: 1,
    target: 'ATHENA_TABLE',
    key: 'mart.sales_daily',
    permissions: ['READ'],
    displayName: '일별 판매 실적',
    description: null,
  },
  {
    dataSourceId: 2,
    target: 'SHARED_RDBMS',
    key: 'common.region',
    permissions: ['READ'],
    displayName: '지역 코드',
    description: null,
  },
  {
    dataSourceId: 3,
    target: 'OBJECT_STORAGE',
    key: 'report-bucket',
    permissions: ['CREATE', 'READ'],
    displayName: '보고서 파일',
    description: null,
  },
]

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function errorResponse(status: number, code: string, message: string): Response {
  return jsonResponse(status, { error: { code, message } })
}

/** 데이터 소스 목록(DS-01) 말고는 응답을 차례로 돌려줍니다. 첫 응답은 프로젝트 상세(PROJ-02)입니다. */
function fetchSequence(...responses: Response[]) {
  const queue = [...responses]
  return vi.fn<typeof fetch>(async (input) =>
    String(input) === '/api/v1/data-sources'
      ? jsonResponse(200, { data: DATA_SOURCES })
      : (queue.shift() ?? errorResponse(500, 'ERR-COMMON-05', '예상하지 못한 요청')),
  )
}

async function mountView(fetchMock: ReturnType<typeof fetchSequence>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(PublishRequestView, {
    props: { projectId: 3 },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

function submitButton(wrapper: Awaited<ReturnType<typeof mountView>>) {
  const button = wrapper.findAll('button').find((b) => b.text() === '요청 보내기')
  if (!button) {
    throw new Error('요청 보내기 버튼이 없습니다.')
  }
  return button
}

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  document.body.innerHTML = ''
})

describe('PublishRequestView', () => {
  it('확인용 버전과 사용 데이터를 보여주고, 업데이트도 승인을 거친다고 안내한다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

    expect(wrapper.find('h2').text()).toBe('공개 요청')
    expect(wrapper.text()).toContain('1.3.8')
    expect(wrapper.text()).toContain('운영 중 1.2.0')
    expect(wrapper.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]').exists()).toBe(true)
    expect(wrapper.find('#data-source-1').attributes('aria-checked')).toBe('true')
    expect(wrapper.find('#data-source-2').attributes('aria-checked')).toBe('true')
    // 앱에 등록하지 않은 데이터 소스도 목록에 있고, 처음에는 고르지 않은 상태입니다.
    expect(wrapper.find('#data-source-3').attributes('aria-checked')).toBe('false')
    expect(wrapper.text()).toContain('보고서 파일')
    expect(wrapper.text()).toContain('쓰기 권한')
    expect(wrapper.text()).toContain('신규')
    expect(wrapper.text()).toContain('운영 중인 앱의 업데이트도 배포 승인을 거친 뒤 공개됩니다.')
    expect(wrapper.text()).toContain('새로 쓰는 데이터 1개')
    expect(wrapper.text()).toContain('사내 전체')
  })

  it('제목 위에 대시보드 › 앱 이름 › 공개 요청 위치를 보여 준다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

    const nav = wrapper.find('nav[aria-label="위치"]')
    expect(nav.findAll('a').map((link) => [link.text(), link.attributes('href')])).toEqual([
      ['대시보드', '/dashboard'],
      ['판매량 대시보드', '/apps/3'],
    ])
    expect(nav.text()).toBe('대시보드판매량 대시보드공개 요청')
  })

  it('앱을 받기 전에는 위치 표시를 그리지 않고, 못 받으면 대시보드만 잇는다', async () => {
    const pending = await mountView(vi.fn<typeof fetch>(() => new Promise<Response>(() => {})))
    expect(pending.find('nav[aria-label="위치"]').exists()).toBe(false)
    pending.unmount()

    const failed = await mountView(
      fetchSequence(errorResponse(500, 'ERR-COMMON-05', '앱을 불러오지 못했습니다.')),
    )
    const nav = failed.find('nav[aria-label="위치"]')
    expect(nav.findAll('a').map((link) => link.attributes('href'))).toEqual(['/dashboard'])
    expect(nav.text()).toBe('대시보드공개 요청')
  })

  it('처음 공개하는 앱이면 처음 공개도 승인을 거친다고 안내한다', async () => {
    const wrapper = await mountView(
      fetchSequence(jsonResponse(200, { data: { ...PROJECT, deployImageName: null } })),
    )

    expect(wrapper.text()).toContain('처음 공개하는 앱은 배포 승인을 거친 뒤 공개됩니다.')
    expect(wrapper.text()).not.toContain('운영 중 ')
  })

  it('변경 내역과 고른 데이터로 요청하고 요청 현황으로 이동한다', async () => {
    const fetchMock = fetchSequence(
      jsonResponse(200, { data: PROJECT }),
      jsonResponse(202, {
        data: {
          publishRequestId: 12,
          projectId: 3,
          status: 'PENDING',
          imageName: PROJECT.developImageName,
          dataSourceIds: [1],
          requestedAt: '2026-10-13T11:02:00+09:00',
        },
      }),
    )
    const push = vi.spyOn(router, 'push').mockResolvedValue(undefined)
    const wrapper = await mountView(fetchMock)

    await wrapper.find('#data-source-2').trigger('click')
    expect(wrapper.text()).not.toContain('새로 쓰는 데이터')
    await wrapper.find('textarea').setValue('  지역·기간 필터 추가  ')
    await submitButton(wrapper).trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/v1/projects/3/deployments/release',
      expect.objectContaining({
        method: 'POST',
        body: JSON.stringify({
          imageName: 'gscode/sales-dashboard:1.3.8',
          changeLog: '지역·기간 필터 추가',
          dataSourceIds: [1],
        }),
      }),
    )
    expect(push).toHaveBeenCalledWith({
      name: 'publish-request-status',
      params: { publishRequestId: 12 },
    })
  })

  it('앱에 등록하지 않은 데이터 소스를 더하면 신규로 세고 요청에 담는다', async () => {
    const fetchMock = fetchSequence(
      jsonResponse(200, { data: PROJECT }),
      jsonResponse(202, {
        data: {
          publishRequestId: 13,
          projectId: 3,
          status: 'PENDING',
          imageName: PROJECT.developImageName,
          dataSourceIds: [1, 2, 3],
          requestedAt: '2026-10-13T11:02:00+09:00',
        },
      }),
    )
    vi.spyOn(router, 'push').mockResolvedValue(undefined)
    const wrapper = await mountView(fetchMock)

    await wrapper.find('#data-source-3').trigger('click')
    expect(wrapper.text()).toContain('새로 쓰는 데이터 2개')
    await wrapper.find('textarea').setValue('보고서 내려받기 추가')
    await submitButton(wrapper).trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/v1/projects/3/deployments/release',
      expect.objectContaining({
        body: JSON.stringify({
          imageName: 'gscode/sales-dashboard:1.3.8',
          changeLog: '보고서 내려받기 추가',
          dataSourceIds: [1, 2, 3],
        }),
      }),
    )
  })

  it('변경 내역이 비어 있으면 보내지 않는다', async () => {
    const fetchMock = fetchSequence(jsonResponse(200, { data: PROJECT }))
    const wrapper = await mountView(fetchMock)

    await wrapper.find('textarea').setValue('   ')
    await submitButton(wrapper).trigger('click')

    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(wrapper.find('textarea').attributes('aria-invalid')).toBe('true')
    expect(wrapper.find('[role=alert]').text()).toContain('변경 내역을 적어 주세요.')
  })

  it('확인용 버전이 바뀌었으면(ERR-DEP-09) 새 버전을 다시 불러와 보여준다', async () => {
    const fetchMock = fetchSequence(
      jsonResponse(200, { data: PROJECT }),
      errorResponse(409, 'ERR-DEP-09', '개발 환경에 배포된 버전이 아닙니다.'),
      jsonResponse(200, { data: { ...PROJECT, developImageName: 'gscode/sales-dashboard:1.3.9' } }),
    )
    const wrapper = await mountView(fetchMock)

    await wrapper.find('textarea').setValue('지역·기간 필터 추가')
    await submitButton(wrapper).trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toBe('개발 환경에 배포된 버전이 아닙니다.')
    expect(wrapper.text()).toContain('1.3.9')
    // 다시 불러와도 적어 둔 변경 내역은 그대로 둡니다.
    expect((wrapper.find('textarea').element as HTMLTextAreaElement).value).toBe(
      '지역·기간 필터 추가',
    )
  })

  it('승인 대기 요청이 이미 있으면(ERR-DEP-03) 서버 메시지를 보여준다', async () => {
    const wrapper = await mountView(
      fetchSequence(
        jsonResponse(200, { data: PROJECT }),
        errorResponse(409, 'ERR-DEP-03', '이미 진행 중인 배포 요청이 있습니다.'),
      ),
    )

    await wrapper.find('textarea').setValue('지역·기간 필터 추가')
    await submitButton(wrapper).trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toBe('이미 진행 중인 배포 요청이 있습니다.')
  })

  it('확인용 배포를 마친 버전이 없으면 확인용 배포로 안내한다', async () => {
    const wrapper = await mountView(
      fetchSequence(
        jsonResponse(200, {
          data: { ...PROJECT, deployImageName: null, developImageName: null },
        }),
      ),
    )

    expect(wrapper.text()).toContain('공개할 버전이 없습니다')
    expect(wrapper.find('a[href="/projects/3/dev-deploy"]').exists()).toBe(true)
    expect(wrapper.findAll('button').some((b) => b.text() === '요청 보내기')).toBe(false)
  })

  it('확인용 버전이 이미 공개된 버전이면 다시 요청하지 않고 확인용 배포로 안내한다', async () => {
    const wrapper = await mountView(
      fetchSequence(
        jsonResponse(200, { data: { ...PROJECT, developImageName: PROJECT.deployImageName } }),
      ),
    )

    expect(wrapper.text()).toContain('이미 공개된 버전입니다')
    expect(wrapper.find('a[href="/projects/3/dev-deploy"]').exists()).toBe(true)
    expect(wrapper.findAll('button').some((b) => b.text() === '요청 보내기')).toBe(false)
  })
})
