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
import XMultiDropdown from '../components/x/XMultiDropdown.vue'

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
  pendingPublishRequest: null,
  latestDevDeployment: null,
  latestReview: null,
  thumbnailUrl: null,
  favorite: false,
  thumbnailCaptureEnabled: false,
}

/** 고를 수 있는 데이터 소스 전부(DS-01). 3은 앱에 등록하지 않았고 쓰기 권한이 있습니다. */
const DATA_SOURCES: DataSource[] = [
  {
    dataSourceId: 1,
    target: 'ATHENA_TABLE',
    key: 'mart.sales_daily',
    bucket: null,
    path: null,
    permissions: ['READ'],
    displayName: '일별 판매 실적',
    description: null,
    dataSchemaFormat: 'JSON_SCHEMA',
  },
  {
    dataSourceId: 2,
    target: 'SHARED_RDBMS',
    key: 'common.region',
    bucket: null,
    path: null,
    permissions: ['READ'],
    displayName: '지역 코드',
    description: null,
    dataSchemaFormat: null,
  },
  {
    dataSourceId: 3,
    target: 'OBJECT_STORAGE',
    key: 'report-bucket/monthly/',
    bucket: 'report-bucket',
    path: 'monthly/',
    permissions: ['CREATE', 'READ'],
    displayName: '보고서 파일',
    description: '월간 판매 보고서 PDF',
    dataSchemaFormat: 'XSD',
  },
]

/** 데이터 모양 원문(DS-05). 1은 JSON Schema, 3은 XSD입니다. */
const SALES_SCHEMA = JSON.stringify({
  $schema: 'https://json-schema.org/draft/2020-12/schema',
  type: 'array',
  contentMediaType: 'text/csv',
  items: {
    type: 'object',
    required: ['date'],
    properties: {
      date: { type: 'string', format: 'date', description: '판매일' },
      amount: { type: ['number', 'null'] },
    },
  },
})
const REPORT_SCHEMA =
  '<xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"><xs:element name="report"/></xs:schema>'
const DATA_SCHEMAS: Record<number, string> = { 1: SALES_SCHEMA, 3: REPORT_SCHEMA }

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function errorResponse(status: number, code: string, message: string): Response {
  return jsonResponse(status, { error: { code, message } })
}

const COMMITS_URL = '/api/v1/projects/3/deployments/release/commits'
const DEPARTMENTS_URL = '/api/v1/access-scope/departments'
const MEMBER_URL = '/api/v1/access-scope/member'

/** 공개 범위로 고를 수 있는 부서. 이름만 옵니다. */
const DEPARTMENTS = [{ department: '영업1팀' }, { department: '재무팀' }]

/** 이름·사번(SCOPE-02)으로 확인되는 사용자. 그 밖의 조합은 찾지 못합니다. */
const MEMBERS: Record<string, { memberId: number; name: string; department: string | null }> = {
  '김영희/A1001': { memberId: 21, name: '김영희', department: '물류팀' },
  '김철수/A1002': { memberId: 22, name: '김철수', department: null },
}

function memberLookupResponse(url: string): Response {
  const query = new URL(url, 'http://localhost').searchParams
  const member = MEMBERS[`${query.get('name')}/${query.get('employeeNo')}`] ?? null
  return jsonResponse(200, { data: { found: member !== null, member } })
}

/** 사내 전체만 고른 공개 범위 */
const COMPANY_WIDE = { companyWide: true, departments: [], memberIds: [] }

/** 변경 커밋(DEP-15) 응답. 넣어 두지 않으면 커밋을 찾지 못한 것(ERR-DEP-11)으로 답합니다. */
let commitResponses: Response[] = []

function commitsResponse(
  titles: string[],
  overrides: { imageName?: string; firstRelease?: boolean; truncated?: boolean } = {},
): Response {
  const firstRelease = overrides.firstRelease ?? false
  return jsonResponse(200, {
    data: {
      projectId: 3,
      imageName: overrides.imageName ?? PROJECT.developImageName,
      previousImageName: firstRelease ? null : PROJECT.deployImageName,
      firstRelease,
      commits: titles.map((title, index) => ({
        sha: `sha-${index}`,
        shortSha: `sha-${index}`,
        title,
        authorName: '홍길동',
        committedAt: '2026-10-20T10:00:00+09:00',
      })),
      truncated: overrides.truncated ?? false,
    },
  })
}

/** 데이터 소스 목록(DS-01)과 변경 커밋(DEP-15) 말고는 응답을 차례로 돌려줍니다. 첫 응답은 프로젝트 상세(PROJ-02)입니다. */
function fetchSequence(...responses: Response[]) {
  const queue = [...responses]
  return vi.fn<typeof fetch>(async (input) => {
    const url = String(input)
    if (url === '/api/v1/data-sources') {
      return jsonResponse(200, { data: DATA_SOURCES })
    }
    const detail = /^\/api\/v1\/data-sources\/(\d+)$/.exec(url)
    if (detail) {
      const source = DATA_SOURCES.find((item) => item.dataSourceId === Number(detail[1]))
      return jsonResponse(200, {
        data: { ...source, dataSchema: DATA_SCHEMAS[Number(detail[1])] ?? null },
      })
    }
    if (url === DEPARTMENTS_URL) {
      return jsonResponse(200, { data: DEPARTMENTS })
    }
    if (url.startsWith(`${MEMBER_URL}?`)) {
      return memberLookupResponse(url)
    }
    if (url === COMMITS_URL) {
      return (
        commitResponses.shift() ??
        errorResponse(404, 'ERR-DEP-11', '공개할 버전의 커밋을 찾을 수 없습니다.')
      )
    }
    return queue.shift() ?? errorResponse(500, 'ERR-COMMON-05', '예상하지 못한 요청')
  })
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

/** 공개 범위의 「사내 전체」를 고릅니다. 공개 범위를 고르지 않으면 요청을 보내지 않습니다. */
async function chooseCompanyWide(wrapper: Awaited<ReturnType<typeof mountView>>) {
  await wrapper.find('#scope-company-wide').setValue(true)
}

function changeLogValue(wrapper: Awaited<ReturnType<typeof mountView>>) {
  return (wrapper.find('textarea').element as HTMLTextAreaElement).value
}

function dataSourceRows(wrapper: Awaited<ReturnType<typeof mountView>>) {
  return wrapper.findAll('#data-source-list li')
}

afterEach(() => {
  commitResponses = []
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  document.body.innerHTML = ''
})

describe('PublishRequestView', () => {
  it('확인용 버전과 사용 데이터를 보여주고, 업데이트도 승인을 거친다고 안내한다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

    expect(wrapper.find('h1').text()).toBe('공개 요청')
    expect(wrapper.text()).toContain('1.3.8')
    expect(wrapper.text()).toContain('운영 중 1.2.0')
    expect(wrapper.find('#data-source-1').attributes('aria-pressed')).toBe('true')
    expect(wrapper.find('#data-source-2').attributes('aria-pressed')).toBe('true')
    // 앱에 등록하지 않은 데이터 소스도 목록에 있고, 처음에는 고르지 않은 상태입니다.
    expect(wrapper.find('#data-source-3').attributes('aria-pressed')).toBe('false')
    expect(wrapper.text()).toContain('보고서 파일')
    expect(wrapper.text()).toContain('쓰기 권한')
    expect(wrapper.text()).toContain('신규')
    expect(wrapper.text()).toContain('운영 중인 앱의 업데이트도 배포 승인을 거친 뒤 공개됩니다.')
    expect(wrapper.text()).toContain('새로 쓰는 데이터 1개')
  })

  it('확인용 주소는 링크 대신 「대시보드 화면 확인하기」 버튼으로 새 탭에서 연다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

    const link = wrapper.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]')
    expect(link.classes()).toContain('x-button')
    expect(link.attributes('target')).toBe('_blank')
    expect(link.attributes('rel')).toBe('noopener noreferrer')
    expect(link.text()).toBe('대시보드 화면 확인하기(새 탭에서 열림)')
    expect(link.find('.sr-only').text()).toBe('(새 탭에서 열림)')
    expect(wrapper.text()).not.toContain('https://sales-dashboard.dev.gscode.co.kr')
  })

  it('백엔드가 있는 앱은 「웹앱 화면 확인하기」로 부른다', async () => {
    const wrapper = await mountView(
      fetchSequence(jsonResponse(200, { data: { ...PROJECT, type: 'FE_BE' } })),
    )

    expect(wrapper.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]').text()).toContain(
      '웹앱 화면 확인하기',
    )
  })

  it('제목 옆이 아니라 제목·값 아래 줄에 설명을 둔다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

    expect(wrapper.find('label[for="change-log"]').text()).toBe('변경 내역')
    // 설명은 입력란 아래 줄의 도움말이고, 입력란이 그 도움말을 설명으로 잇습니다.
    const helpId = wrapper.find('textarea').attributes('aria-describedby')
    expect(wrapper.find(`[id="${helpId}"]`).text()).toBe('승인자가 심사할 때 읽습니다.')
    expect(wrapper.find('legend').text()).toBe('사용 데이터')
    expect(wrapper.find('legend + p').text()).toContain('앱에 등록한 데이터 소스가 골라져 있습니다')
    // 버전 설명은 버전 값 옆 span이 아니라 아래 문단입니다.
    const version = wrapper.findAll('span').find((span) => span.text() === '1.3.8')
    expect(version?.element.nextElementSibling?.tagName).toBe('P')
    expect(version?.element.nextElementSibling?.textContent).toContain(
      '지금 확인용 주소에 떠 있는 버전',
    )
  })

  it('요청을 보내기 전에는 승인 진행 단계와 인증을 보여 주지 않는다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

    expect(wrapper.find('ol[aria-label="진행 단계"]').exists()).toBe(false)
    expect(wrapper.findAll('h3').map((h3) => h3.text())).not.toContain('승인')
    expect(wrapper.text()).not.toContain('https://sales-dashboard.gscode.co.kr')
    expect(wrapper.find('dl').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('인증')
    expect(wrapper.text()).not.toContain('회사 계정(SSO)')
  })

  it('제목 위에 앱 만들기 › 앱 이름 › 공개 요청 위치를 보여 준다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

    const nav = wrapper.find('nav[aria-label="위치"]')
    expect(nav.findAll('a').map((link) => [link.text(), link.attributes('href')])).toEqual([
      ['앱 만들기', '/dashboard'],
      ['판매량 대시보드', '/apps/3'],
    ])
    expect(nav.text()).toBe('앱 만들기판매량 대시보드공개 요청')
  })

  it('앱을 받기 전에는 위치 표시를 그리지 않고, 못 받으면 앱 만들기만 잇는다', async () => {
    const pending = await mountView(vi.fn<typeof fetch>(() => new Promise<Response>(() => {})))
    expect(pending.find('nav[aria-label="위치"]').exists()).toBe(false)
    pending.unmount()

    const failed = await mountView(
      fetchSequence(errorResponse(500, 'ERR-COMMON-05', '앱을 불러오지 못했습니다.')),
    )
    const nav = failed.find('nav[aria-label="위치"]')
    expect(nav.findAll('a').map((link) => link.attributes('href'))).toEqual(['/dashboard'])
    expect(nav.text()).toBe('앱 만들기공개 요청')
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
    expect(wrapper.find('#data-source-2').attributes('aria-pressed')).toBe('false')
    expect(wrapper.text()).not.toContain('새로 쓰는 데이터')
    await wrapper.find('textarea').setValue('  지역·기간 필터 추가  ')
    await chooseCompanyWide(wrapper)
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
          accessScope: COMPANY_WIDE,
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
    await chooseCompanyWide(wrapper)
    await submitButton(wrapper).trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/v1/projects/3/deployments/release',
      expect.objectContaining({
        body: JSON.stringify({
          imageName: 'gscode/sales-dashboard:1.3.8',
          changeLog: '보고서 내려받기 추가',
          dataSourceIds: [1, 2, 3],
          accessScope: COMPANY_WIDE,
        }),
      }),
    )
  })

  it('데이터 모양이 있는 데이터 소스는 펼치면 JSON Schema를 컬럼 표로, 나머지는 원문으로 보여 준다', async () => {
    const fetchMock = fetchSequence(jsonResponse(200, { data: PROJECT }))
    const wrapper = await mountView(fetchMock)

    const rows = dataSourceRows(wrapper)
    // 데이터 모양이 없는 지역 코드에는 스키마 보기가 없습니다.
    expect(rows[1]?.text()).not.toContain('스키마 보기')
    expect(rows[2]?.text()).toContain('report-bucket/monthly/')

    const salesToggle = rows[0]!.findAll('button').find((b) => b.text().includes('스키마 보기'))!
    expect(salesToggle.attributes('aria-expanded')).toBe('false')
    await salesToggle.trigger('click')
    await flushPromises()
    expect(fetchMock).toHaveBeenCalledWith('/api/v1/data-sources/1', expect.anything())
    expect(salesToggle.attributes('aria-expanded')).toBe('true')
    const schema = rows[0]!.get('[data-testid="data-source-schema"]')
    expect(schema.get('[data-testid="data-source-schema-note"]').text()).toBe(
      '한 행씩 담긴 목록입니다. 원본 형식: text/csv',
    )
    expect(
      schema.findAll('tbody tr').map((row) => row.findAll('td').map((cell) => cell.text())),
    ).toEqual([
      ['date', 'string (date)', '필수', '판매일'],
      ['amount', 'number | null', '', ''],
    ])

    const reportToggle = rows[2]!.findAll('button').find((b) => b.text().includes('스키마 보기'))!
    await reportToggle.trigger('click')
    await flushPromises()
    expect(rows[2]!.get('[data-testid="data-source-schema"] pre').text()).toBe(REPORT_SCHEMA)

    // 다시 누르면 접고, 또 펼쳐도 다시 부르지 않습니다.
    await salesToggle.trigger('click')
    expect(rows[0]!.find('[data-testid="data-source-schema"]').exists()).toBe(false)
    await salesToggle.trigger('click')
    await flushPromises()
    expect(
      fetchMock.mock.calls.filter(([input]) => String(input) === '/api/v1/data-sources/1'),
    ).toHaveLength(1)
  })

  it('변경 내역이 비어 있으면 보내지 않는다', async () => {
    const fetchMock = fetchSequence(jsonResponse(200, { data: PROJECT }))
    const wrapper = await mountView(fetchMock)

    await wrapper.find('textarea').setValue('   ')
    await submitButton(wrapper).trigger('click')

    // 프로젝트 상세, 데이터 소스, 변경 커밋만 불렀고 요청은 보내지 않았습니다.
    expect(fetchMock).toHaveBeenCalledTimes(3)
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
    await chooseCompanyWide(wrapper)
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
    await chooseCompanyWide(wrapper)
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

  it('확인용 버전이 공개된 버전과 같아도 요청하고, 공개 범위 · 사용 데이터만 심사한다고 알린다', async () => {
    const fetchMock = fetchSequence(
      jsonResponse(200, { data: { ...PROJECT, developImageName: PROJECT.deployImageName } }),
      jsonResponse(202, {
        data: {
          publishRequestId: 14,
          projectId: 3,
          status: 'PENDING',
          imageName: PROJECT.deployImageName,
          dataSourceIds: [1, 2],
          requestedAt: '2026-11-02T11:02:00+09:00',
        },
      }),
    )
    vi.spyOn(router, 'push').mockResolvedValue(undefined)
    const wrapper = await mountView(fetchMock)

    const notice = wrapper.find('[data-testid="same-version-notice"]')
    expect(notice.attributes('role')).toBe('status')
    expect(notice.text()).toContain('코드는 공개된 버전과 같습니다')
    expect(notice.text()).toContain('공개 범위 · 사용 데이터만 바뀌어 심사합니다.')
    expect(notice.text()).toContain('승인되어도 운영 중인 화면과 데이터는 그대로입니다.')
    expect(wrapper.text()).not.toContain('이미 공개된 버전입니다')

    await wrapper.find('textarea').setValue('공개 범위를 사내 전체로 넓힘')
    await chooseCompanyWide(wrapper)
    await submitButton(wrapper).trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/v1/projects/3/deployments/release',
      expect.objectContaining({
        body: JSON.stringify({
          imageName: 'gscode/sales-dashboard:1.2.0',
          changeLog: '공개 범위를 사내 전체로 넓힘',
          dataSourceIds: [1, 2],
          accessScope: COMPANY_WIDE,
        }),
      }),
    )
  })

  it('중지된 앱이 같은 버전으로 요청하면 승인되면 다시 운영된다고 알린다', async () => {
    const wrapper = await mountView(
      fetchSequence(
        jsonResponse(200, {
          data: { ...PROJECT, status: 'STOPPED', developImageName: PROJECT.deployImageName },
        }),
      ),
    )

    const notice = wrapper.find('[data-testid="same-version-notice"]')
    expect(notice.text()).toContain('승인되면 이 버전으로 다시 운영됩니다.')
    expect(submitButton(wrapper).exists()).toBe(true)
  })

  it('버전이 바뀐 요청에는 같은 버전 안내를 두지 않는다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

    expect(wrapper.find('[data-testid="same-version-notice"]').exists()).toBe(false)
  })

  describe('변경 내역 기본값', () => {
    it('다시 공개하면 지난 공개 이후 커밋 제목을 글머리표로 채운다', async () => {
      commitResponses = [commitsResponse(['기간 필터 추가', '지역 필터 추가'])]
      const fetchMock = fetchSequence(jsonResponse(200, { data: PROJECT }))
      const wrapper = await mountView(fetchMock)

      expect(fetchMock).toHaveBeenCalledWith(COMMITS_URL, expect.anything())
      expect(changeLogValue(wrapper)).toBe('- 기간 필터 추가\n- 지역 필터 추가')
      expect(wrapper.text()).toContain('지난 공개 이후 커밋 제목으로 채웠습니다.')
      expect(wrapper.text()).toContain(`${changeLogValue(wrapper).length} / 2000`)
    })

    it('처음 공개하면 앱을 만든 뒤 커밋으로 채웠다고 알린다', async () => {
      commitResponses = [commitsResponse(['판매가격 차트 추가'], { firstRelease: true })]
      const wrapper = await mountView(
        fetchSequence(jsonResponse(200, { data: { ...PROJECT, deployImageName: null } })),
      )

      expect(changeLogValue(wrapper)).toBe('- 판매가격 차트 추가')
      expect(wrapper.text()).toContain('앱을 만든 뒤 커밋 제목으로 채웠습니다.')
    })

    it('2000자를 넘으면 넘기 전 줄까지만 채우고 잘렸다고 알린다', async () => {
      const titles = Array.from({ length: 30 }, (_, i) => `${i + 1}번 변경 ${'가'.repeat(90)}`)
      commitResponses = [commitsResponse(titles)]
      const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

      const lines = changeLogValue(wrapper).split('\n')
      expect(changeLogValue(wrapper).length).toBeLessThanOrEqual(2000)
      expect(lines.length).toBeLessThan(30)
      // 줄 중간에서 자르지 않습니다.
      expect(lines.every((line) => line.startsWith('- ') && line.endsWith('가'))).toBe(true)
      expect(wrapper.text()).toContain('커밋이 많아 최근 커밋 제목만 채웠습니다.')
    })

    it('서버가 최근 커밋만 줬으면(truncated) 잘렸다고 알린다', async () => {
      commitResponses = [commitsResponse(['기간 필터 추가'], { truncated: true })]
      const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

      expect(changeLogValue(wrapper)).toBe('- 기간 필터 추가')
      expect(wrapper.text()).toContain('커밋이 많아 최근 커밋 제목만 채웠습니다.')
    })

    it('커밋을 찾지 못하면(ERR-DEP-11) 비워 두고 오류를 띄우지 않는다', async () => {
      const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

      expect(changeLogValue(wrapper)).toBe('')
      expect(wrapper.find('[role=alert]').exists()).toBe(false)
    })

    it('공개할 버전이 없거나 공개된 버전과 같은 버전이면 변경 커밋을 부르지 않는다', async () => {
      const none = fetchSequence(
        jsonResponse(200, { data: { ...PROJECT, developImageName: null } }),
      )
      await mountView(none)
      expect(none).not.toHaveBeenCalledWith(COMMITS_URL, expect.anything())

      const same = fetchSequence(
        jsonResponse(200, { data: { ...PROJECT, developImageName: PROJECT.deployImageName } }),
      )
      await mountView(same)
      expect(same).not.toHaveBeenCalledWith(COMMITS_URL, expect.anything())
    })

    it('확인용 버전이 바뀌면 고치지 않은 기본값만 새 버전 커밋으로 다시 채운다', async () => {
      const newImage = 'gscode/sales-dashboard:1.3.9'
      commitResponses = [
        commitsResponse(['기간 필터 추가']),
        commitsResponse(['기간 필터 추가', '오류 수정'], { imageName: newImage }),
      ]
      const wrapper = await mountView(
        fetchSequence(
          jsonResponse(200, { data: PROJECT }),
          errorResponse(409, 'ERR-DEP-09', '개발 환경에 배포된 버전이 아닙니다.'),
          jsonResponse(200, { data: { ...PROJECT, developImageName: newImage } }),
        ),
      )

      await chooseCompanyWide(wrapper)
      await submitButton(wrapper).trigger('click')
      await flushPromises()

      expect(changeLogValue(wrapper)).toBe('- 기간 필터 추가\n- 오류 수정')
    })

    it('사용자가 고친 변경 내역은 새 버전 커밋으로 덮어쓰지 않는다', async () => {
      const newImage = 'gscode/sales-dashboard:1.3.9'
      commitResponses = [
        commitsResponse(['기간 필터 추가']),
        commitsResponse(['기간 필터 추가', '오류 수정'], { imageName: newImage }),
      ]
      const wrapper = await mountView(
        fetchSequence(
          jsonResponse(200, { data: PROJECT }),
          errorResponse(409, 'ERR-DEP-09', '개발 환경에 배포된 버전이 아닙니다.'),
          jsonResponse(200, { data: { ...PROJECT, developImageName: newImage } }),
        ),
      )

      await wrapper.find('textarea').setValue('- 기간 필터로 원하는 기간만 볼 수 있습니다.')
      await chooseCompanyWide(wrapper)
      await submitButton(wrapper).trigger('click')
      await flushPromises()

      expect(changeLogValue(wrapper)).toBe('- 기간 필터로 원하는 기간만 볼 수 있습니다.')
    })

    it('AI 도구에 붙여 넣을 변경 내역 작성 프롬프트를 복사하고 알린다', async () => {
      const writeText = vi.fn<(text: string) => Promise<void>>().mockResolvedValue(undefined)
      vi.stubGlobal('navigator', { clipboard: { writeText } })
      const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

      const copy = wrapper.findAll('button').find((b) => b.text() === 'AI에게 맡길 프롬프트 복사')
      await copy!.trigger('click')
      await flushPromises()

      const prompt = writeText.mock.calls[0]![0]
      expect(prompt).toContain(
        'GSCode 앱 「판매량 대시보드」의 공개 요청 화면에 붙여 넣을 변경 내역을 써 줘.',
      )
      expect(prompt).toContain('마지막 공개 이후(처음 공개면 처음부터) 커밋')
      expect(prompt).toContain('2000자 이내')
      expect(copy!.text()).toBe('프롬프트를 복사했습니다')
      expect(wrapper.find('[role=status]').text()).toBe(
        'AI 도구에 붙여 넣을 프롬프트를 클립보드에 복사했습니다.',
      )
    })
  })

  describe('사용 데이터 고르기', () => {
    it('검색어로 이름·설명·테이블명을 걸러 보여 주고, 맞는 것이 없으면 알린다', async () => {
      const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))
      const search = wrapper.find('input[type="search"]')

      expect(search.attributes('aria-controls')).toBe('data-source-list')
      expect(dataSourceRows(wrapper)).toHaveLength(3)

      await search.setValue('지역')
      expect(dataSourceRows(wrapper).map((row) => row.text())).toEqual([
        expect.stringContaining('지역 코드'),
      ])

      await search.setValue('PDF')
      expect(dataSourceRows(wrapper).map((row) => row.text())).toEqual([
        expect.stringContaining('보고서 파일'),
      ])

      await search.setValue('MART.SALES')
      expect(dataSourceRows(wrapper).map((row) => row.text())).toEqual([
        expect.stringContaining('일별 판매 실적'),
      ])

      await search.setValue('없는 데이터')
      expect(dataSourceRows(wrapper)).toHaveLength(0)
      expect(wrapper.text()).toContain('「없는 데이터」에 맞는 데이터 소스가 없습니다.')
      // 걸러도 고른 데이터는 그대로입니다.
      expect(wrapper.find('[data-testid="selected-data-sources"]').text()).toContain(
        '사용하는 데이터 2개 · 일별 판매 실적, 지역 코드',
      )
    })

    it('오른쪽 「사용」 버튼으로 켜고 끄며, 사용 중인 행을 하이라이트하고 아래에 정리한다', async () => {
      const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))
      const summary = () => wrapper.find('[data-testid="selected-data-sources"]').text()
      const row = (id: number) => wrapper.find(`#data-source-${id}`).element.closest('li')!

      const toggle = wrapper.find('#data-source-3')
      expect(toggle.text()).toBe('보고서 파일 사용')
      expect(row(3).className).not.toContain('publish__source--selected')
      expect(row(3).hasAttribute('data-selected')).toBe(false)

      await toggle.trigger('click')
      expect(toggle.attributes('aria-pressed')).toBe('true')
      expect(row(3).className).toContain('publish__source--selected')
      expect(row(3).hasAttribute('data-selected')).toBe(true)
      expect(summary()).toContain('사용하는 데이터 3개 · 일별 판매 실적, 지역 코드, 보고서 파일')

      await wrapper.find('#data-source-1').trigger('click')
      await wrapper.find('#data-source-2').trigger('click')
      await toggle.trigger('click')
      expect(row(1).className).not.toContain('publish__source--selected')
      expect(summary()).toBe('사용하는 데이터 없음')
    })

    it('목록은 높이가 정해진 스크롤 영역에 두고, 고른 데이터 정리는 그 밖에 둔다', async () => {
      const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

      const scrollArea = wrapper.find('[data-testid="data-source-scroll"]')
      expect(scrollArea.classes()).toContain('publish__sources')
      expect(scrollArea.find('#data-source-list').exists()).toBe(true)
      expect(scrollArea.find('[data-testid="selected-data-sources"]').exists()).toBe(false)
    })
  })

  describe('공개 범위', () => {
    const RELEASE_URL = '/api/v1/projects/3/deployments/release'

    function releaseBodies(fetchMock: ReturnType<typeof fetchSequence>) {
      return fetchMock.mock.calls
        .filter(([url]) => String(url) === RELEASE_URL)
        .map(([, init]) => JSON.parse(String(init?.body)))
    }

    function scopeSection(wrapper: Awaited<ReturnType<typeof mountView>>) {
      const fieldset = wrapper
        .findAll('fieldset')
        .find((field) => field.find('legend').text() === '공개 범위')
      if (!fieldset) {
        throw new Error('공개 범위 칸이 없습니다.')
      }
      return fieldset
    }

    function memberInput(wrapper: Awaited<ReturnType<typeof mountView>>, label: string) {
      return scopeSection(wrapper).find(
        `[data-testid="member-lookup"] input[aria-label="${label}"]`,
      )
    }

    async function findMember(
      wrapper: Awaited<ReturnType<typeof mountView>>,
      name: string,
      employeeNo: string,
    ) {
      await memberInput(wrapper, '이름').setValue(name)
      await memberInput(wrapper, '사번').setValue(employeeNo)
      await wrapper.find('#member-lookup-button').trigger('click')
      await flushPromises()
    }

    it('세 가지를 고르지 않은 채로 시작하고, 공개 주소에만 적용된다고 안내한다', async () => {
      const fetchMock = fetchSequence(jsonResponse(200, { data: PROJECT }))
      const wrapper = await mountView(fetchMock)
      const section = scopeSection(wrapper)

      const boxes = section.findAll('input[type="checkbox"]')
      expect(boxes.map((box) => (box.element as HTMLInputElement).checked)).toEqual([
        false,
        false,
        false,
      ])
      expect(section.text()).toContain('사내 전체')
      expect(section.text()).toContain('부서 선택')
      expect(section.text()).toContain('사용자 선택')
      expect(section.text()).toContain('공개 범위는 공개 주소에만 적용됩니다.')
      expect(section.text()).toContain('승인자·관리자와 담당 현업자는 공개 범위와')
      // 부서·사용자 칸은 켜기 전에는 그리지 않고, 부서 목록도 부르지 않습니다.
      expect(section.find('[data-testid="scope-department-dropdown"]').exists()).toBe(false)
      expect(section.find('[data-testid="member-lookup"]').exists()).toBe(false)
      expect(fetchMock).not.toHaveBeenCalledWith(DEPARTMENTS_URL, expect.anything())
    })

    it('공개 범위를 고르지 않으면 보내지 않고, 고르면 안내를 지운다', async () => {
      const fetchMock = fetchSequence(jsonResponse(200, { data: PROJECT }))
      const wrapper = await mountView(fetchMock)

      await wrapper.find('textarea').setValue('지역·기간 필터 추가')
      await submitButton(wrapper).trigger('click')
      await flushPromises()

      expect(releaseBodies(fetchMock)).toHaveLength(0)
      expect(wrapper.find('[role=alert]').text()).toBe('공개 범위를 확인해 주세요.')
      expect(wrapper.find('#access-scope-error').text()).toBe('공개 범위를 하나 이상 고르세요.')

      await chooseCompanyWide(wrapper)
      expect(wrapper.find('#access-scope-error').exists()).toBe(false)
    })

    it('부서 선택 · 사용자 선택을 켜고 대상을 고르지 않으면 보내지 않는다', async () => {
      const fetchMock = fetchSequence(jsonResponse(200, { data: PROJECT }))
      const wrapper = await mountView(fetchMock)

      await wrapper.find('textarea').setValue('지역·기간 필터 추가')
      await wrapper.find('#scope-department').setValue(true)
      await wrapper.find('#scope-member').setValue(true)
      await flushPromises()
      await submitButton(wrapper).trigger('click')
      await flushPromises()

      expect(releaseBodies(fetchMock)).toHaveLength(0)
      expect(scopeSection(wrapper).text()).toContain('공개할 부서를 하나 이상 고르세요.')
      expect(scopeSection(wrapper).text()).toContain('공개할 사용자를 찾아 한 명 이상 더하세요.')
    })

    it('부서를 목록에서 고르고 사용자를 찾아 더한 대상만 accessScope로 보낸다', async () => {
      const fetchMock = fetchSequence(
        jsonResponse(200, { data: PROJECT }),
        jsonResponse(202, {
          data: {
            publishRequestId: 14,
            projectId: 3,
            status: 'PENDING',
            imageName: PROJECT.developImageName,
            dataSourceIds: [1, 2],
            requestedAt: '2026-11-02T11:02:00+09:00',
          },
        }),
      )
      vi.spyOn(router, 'push').mockResolvedValue(undefined)
      const wrapper = await mountView(fetchMock)
      await wrapper.find('textarea').setValue('지역·기간 필터 추가')

      // 부서 선택을 켜면 부서 목록을 불러와 고르게 합니다.
      await wrapper.find('#scope-department').setValue(true)
      await flushPromises()
      expect(fetchMock).toHaveBeenCalledWith(DEPARTMENTS_URL, expect.anything())
      const dropdown = wrapper.findComponent(XMultiDropdown)
      // 부서 인원 수는 받지도 보여 주지도 않습니다.
      expect(dropdown.props('items')).toEqual([
        { text: '영업1팀', value: '영업1팀' },
        { text: '재무팀', value: '재무팀' },
      ])
      dropdown.vm.$emit('update:modelValue', ['영업1팀', '재무팀'])
      await flushPromises()
      const departmentChips = wrapper.find('[aria-label="고른 부서"]')
      expect(departmentChips.text()).toContain('영업1팀')
      expect(departmentChips.text()).toContain('재무팀')

      // 사용자 선택을 켜고 이름·사번으로 확인한 사용자를 더하고 뺍니다.
      await wrapper.find('#scope-member').setValue(true)
      await findMember(wrapper, ' 김영희 ', ' A1001 ')
      expect(fetchMock).toHaveBeenCalledWith(
        `${MEMBER_URL}?name=${encodeURIComponent('김영희')}&employeeNo=A1001`,
        expect.anything(),
      )
      const found = wrapper.find('[data-testid="member-lookup-found"]')
      expect(found.text()).toContain('김영희(물류팀)')
      await wrapper.find('#member-21').trigger('click')
      // 더하면 다음 사람을 입력하도록 칸과 결과를 비웁니다.
      expect((memberInput(wrapper, '이름').element as HTMLInputElement).value).toBe('')
      expect((memberInput(wrapper, '사번').element as HTMLInputElement).value).toBe('')
      expect(wrapper.find('[data-testid="member-lookup-found"]').exists()).toBe(false)

      // 이미 더한 사람을 다시 확인하면 「더함」으로 막습니다.
      await findMember(wrapper, '김영희', 'A1001')
      expect(wrapper.find('#member-21').attributes('disabled')).toBeDefined()
      await findMember(wrapper, '김철수', 'A1002')
      await wrapper.find('#member-22').trigger('click')
      const memberChips = () => wrapper.find('[aria-label="고른 사용자"]')
      expect(memberChips().text()).toContain('김영희(물류팀)')
      expect(memberChips().text()).toContain('김철수')
      await memberChips().find('[data-member-id="22"] button[aria-label="삭제"]').trigger('click')
      expect(memberChips().text()).not.toContain('김철수')

      await submitButton(wrapper).trigger('click')
      await flushPromises()

      expect(releaseBodies(fetchMock)).toEqual([
        {
          imageName: 'gscode/sales-dashboard:1.3.8',
          changeLog: '지역·기간 필터 추가',
          dataSourceIds: [1, 2],
          accessScope: { companyWide: false, departments: ['영업1팀', '재무팀'], memberIds: [21] },
        },
      ])
    })

    it('부서를 고른 뒤 부서 선택을 끄면 그 부서는 보내지 않는다', async () => {
      const fetchMock = fetchSequence(
        jsonResponse(200, { data: PROJECT }),
        errorResponse(409, 'ERR-DEP-03', '이미 진행 중인 배포 요청이 있습니다.'),
      )
      const wrapper = await mountView(fetchMock)
      await wrapper.find('textarea').setValue('지역·기간 필터 추가')
      await wrapper.find('#scope-department').setValue(true)
      await flushPromises()
      wrapper.findComponent(XMultiDropdown).vm.$emit('update:modelValue', ['재무팀'])
      await wrapper.find('#scope-department').setValue(false)
      await chooseCompanyWide(wrapper)

      await submitButton(wrapper).trigger('click')
      await flushPromises()

      expect(releaseBodies(fetchMock).map((body) => body.accessScope)).toEqual([COMPANY_WIDE])
    })

    it('서버가 부서 · 사용자 field error를 주면 해당 자리에 보여 준다', async () => {
      const wrapper = await mountView(
        fetchSequence(
          jsonResponse(200, { data: PROJECT }),
          jsonResponse(400, {
            error: {
              code: 'ERR-COMMON-01',
              message: '입력 값을 확인해 주세요.',
              fields: [
                { field: 'accessScope.departments', reason: '없는 부서입니다: 영업1팀' },
                { field: 'accessScope.memberIds', reason: '활동 중인 회원이 아닙니다: 21' },
              ],
            },
          }),
        ),
      )
      await wrapper.find('textarea').setValue('지역·기간 필터 추가')
      await wrapper.find('#scope-department').setValue(true)
      await flushPromises()
      wrapper.findComponent(XMultiDropdown).vm.$emit('update:modelValue', ['영업1팀'])
      await wrapper.find('#scope-member').setValue(true)
      await findMember(wrapper, '김영희', 'A1001')
      await wrapper.find('#member-21').trigger('click')

      await submitButton(wrapper).trigger('click')
      await flushPromises()

      expect(wrapper.find('[role=alert]').text()).toBe('입력 값을 확인해 주세요.')
      const errors = scopeSection(wrapper)
        .findAll('.x-helper-text--error')
        .map((error) => error.text())
      expect(errors).toEqual(['없는 부서입니다: 영업1팀', '활동 중인 회원이 아닙니다: 21'])
    })

    it('서버가 accessScope를 거절하면 공개 범위 선택 아래에 보여 준다', async () => {
      const wrapper = await mountView(
        fetchSequence(
          jsonResponse(200, { data: PROJECT }),
          jsonResponse(400, {
            error: {
              code: 'ERR-COMMON-01',
              message: '입력 값을 확인해 주세요.',
              fields: [{ field: 'accessScope', reason: '필수 값입니다.' }],
            },
          }),
        ),
      )
      await wrapper.find('textarea').setValue('지역·기간 필터 추가')
      await chooseCompanyWide(wrapper)

      await submitButton(wrapper).trigger('click')
      await flushPromises()

      expect(wrapper.find('#access-scope-error').text()).toBe('필수 값입니다.')
    })

    it('이름과 사번이 모두 맞지 않으면 찾지 못했다고 알리고, 입력을 바꾸면 결과를 지운다', async () => {
      const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))
      await wrapper.find('#scope-member').setValue(true)
      await flushPromises()

      // 이름이나 사번이 비면 확인하지 않습니다.
      await memberInput(wrapper, '이름').setValue('김영희')
      expect(wrapper.find('#member-lookup-button').attributes('disabled')).toBeDefined()

      await findMember(wrapper, '김영희', 'A9999')

      const missing = scopeSection(wrapper).find('[data-testid="member-lookup-missing"]')
      expect(missing.text()).toBe(
        '이름과 사번이 모두 맞는 사용자를 찾지 못했습니다. 이름과 사번을 다시 확인해 주세요.',
      )
      // 빨간 오류 글자가 아니라 안내 글자로 보여 줍니다.
      expect(missing.classes()).toContain('x-fc--secondary')
      expect(scopeSection(wrapper).find('.x-helper-text--error').exists()).toBe(false)

      await memberInput(wrapper, '사번').setValue('A1001')
      expect(scopeSection(wrapper).find('[data-testid="member-lookup-missing"]').exists()).toBe(
        false,
      )
    })

    it('확인 횟수를 넘으면(ERR-SCOPE-01) 서버 메시지를 사용자 칸 아래에 보여 준다', async () => {
      const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))
      await wrapper.find('#scope-member').setValue(true)
      vi.stubGlobal(
        'fetch',
        vi.fn<typeof fetch>(async () =>
          errorResponse(
            429,
            'ERR-SCOPE-01',
            '사용자 확인을 너무 자주 했습니다. 1분 뒤 다시 시도해 주세요.',
          ),
        ),
      )

      await findMember(wrapper, '김영희', 'A1001')

      expect(scopeSection(wrapper).find('.x-helper-text--error').text()).toBe(
        '사용자 확인을 너무 자주 했습니다. 1분 뒤 다시 시도해 주세요.',
      )
      expect(wrapper.find('[data-testid="member-lookup-found"]').exists()).toBe(false)
    })
  })
})
