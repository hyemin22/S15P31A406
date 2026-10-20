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

import type { ApprovalDetail, ReviewResult } from '../api/approval'
import router from '../router'
import ApprovalReviewView from '../views/ApprovalReviewView.vue'

const PENDING: ApprovalDetail = {
  publishRequestId: 101,
  projectId: 1,
  projectName: '판매량 대시보드',
  imageName: 'gscode/sales-dashboard:1.3.8',
  changeLog: '지역·기간 필터 추가',
  requester: { memberId: 11, name: '홍길동' },
  firstRelease: false,
  dataSources: [
    {
      dataSourceId: 1,
      displayName: '일별 판매 실적',
      target: 'ATHENA_TABLE',
      key: 'mart.sales_daily',
      permissions: ['READ'],
      isNew: false,
      excluded: false,
    },
    {
      dataSourceId: 2,
      displayName: '재고',
      target: 'SHARED_RDBMS',
      key: 'ops.stock',
      permissions: ['READ', 'UPDATE'],
      isNew: true,
      excluded: false,
    },
  ],
  status: 'PENDING',
  requestedAt: '2026-10-20T09:00:00+09:00',
  reviewer: null,
  reviewerComment: null,
  closedAt: null,
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  devServiceUrl: 'https://sales-dashboard-dev.gscode.co.kr',
}

function result(overrides: Partial<ReviewResult>): ReviewResult {
  return {
    publishRequestId: 101,
    projectId: 1,
    status: 'APPROVED',
    reviewer: { memberId: 2, name: '김승인' },
    reviewerComment: null,
    closedAt: '2026-10-20T10:30:00+09:00',
    ...overrides,
  }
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

/**
 * 상세(APR-02)는 [details]를 차례로(마지막 것은 계속) 돌려주고, 판정(APR-03~05)은 [decision]을 돌려줍니다.
 */
function stubApi(details: ApprovalDetail[], decision?: Response) {
  const queue = [...details]
  const mock = vi.fn<typeof fetch>(async (input, init) => {
    if (init?.method === 'POST') {
      return decision ?? errorResponse(500, 'ERR-COMMON-05', '예상하지 못한 요청')
    }
    const detail = queue.length > 1 ? queue.shift()! : queue[0]
    return detail
      ? jsonResponse(200, { data: detail })
      : errorResponse(404, 'ERR-DEP-01', '요청한 배포 요청을 찾을 수 없습니다.')
  })
  vi.stubGlobal('fetch', mock)
  return mock
}

async function mountReview(publishRequestId = 101) {
  const wrapper = mount(ApprovalReviewView, {
    props: { publishRequestId },
    global: { plugins: [router] },
  })
  await flushPromises()
  return wrapper
}

function buttonByText(wrapper: Awaited<ReturnType<typeof mountReview>>, text: string) {
  const button = wrapper.findAll('button').find((b) => b.text() === text)
  if (!button) {
    throw new Error(`${text} 버튼이 없습니다.`)
  }
  return button
}

function postBody(fetchMock: ReturnType<typeof stubApi>) {
  const call = fetchMock.mock.calls.find(([, init]) => init?.method === 'POST')
  return JSON.parse(String(call?.[1]?.body)) as Record<string, unknown>
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('ApprovalReviewView', () => {
  it('요청 내용과 요청된 데이터 소스의 권한·신규 여부를 보여준다', async () => {
    const fetchMock = stubApi([PENDING])
    const wrapper = await mountReview()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/approvals/101',
      expect.objectContaining({ method: 'GET' }),
    )
    expect(wrapper.find('h2').text()).toBe('판매량 대시보드 1.3.8')
    expect(wrapper.text()).toContain('지역·기간 필터 추가')
    expect(wrapper.text()).toContain('업데이트')
    expect(wrapper.text()).toContain('데이터 +1')
    const items = wrapper.findAll('ul[aria-label="요청된 데이터 소스"] li')
    expect(items).toHaveLength(2)
    expect(items[0]!.text()).not.toContain('신규')
    expect(items[1]!.text()).toContain('신규')
    expect(items[1]!.text()).toContain('쓰기 권한')
    expect(items[1]!.text()).toContain('공용 PostgreSQL · ops.stock · 읽기 · 수정')
    expect(wrapper.find('#review-data-source-2').attributes('aria-checked')).toBe('true')
    expect(wrapper.find('a[href="https://sales-dashboard-dev.gscode.co.kr"]').exists()).toBe(true)
  })

  it('의견 없이 반려하면 서버에 보내지 않고 의견을 적으라고 알린다', async () => {
    const fetchMock = stubApi([PENDING])
    const wrapper = await mountReview()

    await buttonByText(wrapper, '반려').trigger('click')

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[role=alert]').text()).toBe('보완 요청과 반려는 의견을 적어야 합니다.')
    expect(wrapper.find('textarea').attributes('aria-invalid')).toBe('true')
  })

  it('보완 요청은 의견을 사유로 보내고, 판정 결과를 보여준다', async () => {
    const decided = result({ status: 'CHANGE_REQUIRED', reviewerComment: '캐시를 적용해 주세요.' })
    const fetchMock = stubApi(
      [PENDING, { ...PENDING, ...decided, projectName: PENDING.projectName }],
      jsonResponse(200, { data: decided }),
    )
    const wrapper = await mountReview()

    await wrapper.find('textarea').setValue('  캐시를 적용해 주세요.  ')
    await buttonByText(wrapper, '보완 요청').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/approvals/101/request-changes',
      expect.objectContaining({ method: 'POST', body: '{"reason":"캐시를 적용해 주세요."}' }),
    )
    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(wrapper.text()).toContain('김승인 · 10.20 10:30')
    expect(wrapper.text()).toContain('캐시를 적용해 주세요.')
  })

  it('승인은 의견 없이 보낼 수 있다', async () => {
    const decided = result({})
    const fetchMock = stubApi(
      [PENDING, { ...PENDING, ...decided }],
      jsonResponse(200, { data: decided }),
    )
    const wrapper = await mountReview()

    await buttonByText(wrapper, '승인').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/approvals/101/approve',
      expect.objectContaining({ body: '{}' }),
    )
    expect(wrapper.text()).toContain('의견 없음')
  })

  it('데이터 소스를 제외해 승인하려면 의견이 있어야 하고, 제외한 데이터 소스를 함께 보낸다', async () => {
    const decided = result({ reviewerComment: '재고 쓰기는 허용하지 않습니다.' })
    const approved: ApprovalDetail = {
      ...PENDING,
      ...decided,
      dataSources: PENDING.dataSources.map((source) => ({
        ...source,
        excluded: source.dataSourceId === 2,
      })),
    }
    const fetchMock = stubApi([PENDING, approved], jsonResponse(200, { data: decided }))
    const wrapper = await mountReview()

    await wrapper.find('#review-data-source-2').trigger('click')
    expect(wrapper.find('#review-data-source-2').attributes('aria-checked')).toBe('false')
    expect(wrapper.findAll('ul[aria-label="요청된 데이터 소스"] li')[1]!.text()).toContain('제외')
    await buttonByText(wrapper, '승인').trigger('click')

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[role=alert]').text()).toBe(
      '데이터 소스를 제외하고 승인하려면 의견을 적어야 합니다.',
    )

    await wrapper.find('textarea').setValue('재고 쓰기는 허용하지 않습니다.')
    await buttonByText(wrapper, '승인').trigger('click')
    await flushPromises()

    expect(postBody(fetchMock)).toEqual({
      reason: '재고 쓰기는 허용하지 않습니다.',
      excludedDataSourceIds: [2],
    })
    // 판정 뒤 다시 불러온 상세의 제외 표시를 보여 줍니다.
    expect(wrapper.find('#review-data-source-2').exists()).toBe(false)
    expect(wrapper.findAll('ul[aria-label="요청된 데이터 소스"] li')[1]!.text()).toContain('제외')
  })

  it('반려할 때는 체크를 풀어 둔 데이터 소스를 보내지 않는다', async () => {
    const decided = result({ status: 'REJECTED', reviewerComment: '다시 확인해 주세요.' })
    const fetchMock = stubApi(
      [PENDING, { ...PENDING, ...decided }],
      jsonResponse(200, { data: decided }),
    )
    const wrapper = await mountReview()

    await wrapper.find('#review-data-source-2').trigger('click')
    await wrapper.find('textarea').setValue('다시 확인해 주세요.')
    await buttonByText(wrapper, '반려').trigger('click')
    await flushPromises()

    expect(postBody(fetchMock)).toEqual({ reason: '다시 확인해 주세요.' })
  })

  it('다른 승인자가 먼저 판정했으면(409) 상세를 다시 불러와 그 판정을 보여준다', async () => {
    stubApi(
      [
        PENDING,
        {
          ...PENDING,
          status: 'APPROVED',
          reviewer: { memberId: 3, name: '이승인' },
          closedAt: '2026-10-20T10:25:00+09:00',
        },
      ],
      errorResponse(409, 'ERR-APR-01', '이미 처리된 승인 요청입니다.'),
    )
    const wrapper = await mountReview()

    await buttonByText(wrapper, '승인').trigger('click')
    await flushPromises()

    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(wrapper.text()).toContain('이승인 · 10.20 10:25')
    expect(wrapper.find('[role=status]').text()).toBe('이미 처리된 승인 요청입니다.')
  })

  it('그 밖의 서버 오류는 메시지를 보여주고 판정 칸을 남긴다', async () => {
    stubApi([PENDING], errorResponse(403, 'ERR-COMMON-03', '접근 권한이 없습니다.'))
    const wrapper = await mountReview()

    await buttonByText(wrapper, '승인').trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toBe('접근 권한이 없습니다.')
    expect(wrapper.find('textarea').exists()).toBe(true)
  })

  it('처리가 끝난 요청은 판정 버튼 대신 결과를 보여준다', async () => {
    stubApi([
      {
        ...PENDING,
        status: 'CHANGE_REQUIRED',
        reviewer: { memberId: 2, name: '김승인' },
        reviewerComment: '차량 번호가 그대로 보입니다.',
        closedAt: '2026-10-19T15:00:00+09:00',
      },
    ])
    const wrapper = await mountReview()

    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(wrapper.text()).toContain('보완 요청')
    expect(wrapper.text()).toContain('차량 번호가 그대로 보입니다.')
    expect(wrapper.text()).not.toContain('확인용 주소 열기')
  })

  it('없는 요청이면 찾을 수 없다고 알린다', async () => {
    stubApi([])
    const wrapper = await mountReview(9999)

    expect(wrapper.find('h2').text()).toBe('요청을 찾을 수 없습니다')
  })
})
