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
    description: '월간 판매 보고서 PDF',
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

const COMMITS_URL = '/api/v1/projects/3/deployments/release/commits'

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

  it('요청을 보내기 전에는 승인 진행 단계와 인증·공개 범위를 보여 주지 않는다', async () => {
    const wrapper = await mountView(fetchSequence(jsonResponse(200, { data: PROJECT })))

    expect(wrapper.find('ol[aria-label="진행 단계"]').exists()).toBe(false)
    expect(wrapper.findAll('h3').map((h3) => h3.text())).not.toContain('승인')
    expect(wrapper.text()).not.toContain('https://sales-dashboard.gscode.co.kr')
    expect(wrapper.find('dl').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('인증')
    expect(wrapper.text()).not.toContain('회사 계정(SSO)')
    expect(wrapper.text()).not.toContain('사내 전체')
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

    it('공개할 수 없는 상태면 변경 커밋을 부르지 않는다', async () => {
      const fetchMock = fetchSequence(
        jsonResponse(200, { data: { ...PROJECT, developImageName: PROJECT.deployImageName } }),
      )
      await mountView(fetchMock)

      expect(fetchMock).not.toHaveBeenCalledWith(COMMITS_URL, expect.anything())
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
})
