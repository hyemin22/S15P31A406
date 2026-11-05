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
    },
    {
      dataSourceId: 2,
      displayName: '재고',
      target: 'SHARED_RDBMS',
      key: 'ops.stock',
      permissions: ['READ', 'UPDATE'],
      isNew: true,
    },
  ],
  status: 'PENDING',
  requestedAt: '2026-10-20T09:00:00+09:00',
  reviewer: null,
  reviewerComment: null,
  closedAt: null,
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  devServiceUrl: 'https://sales-dashboard.dev.gscode.co.kr',
  trivyResult: {
    status: 'PASS',
    scanId: null,
    scannedAt: '2026-10-20T09:05:00+09:00',
    trivyVersion: '0.58.0',
    dbUpdatedAt: null,
    summary: {},
    findings: [],
    buildUrl: null,
    error: null,
  },
  ragResult: null,
  approvalBlock: null,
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
 * 상세(APR-02)는 [details]를 차례로(마지막 것은 계속) 돌려주고, 판정(APR-03·04)은 [decision]을 돌려줍니다.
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

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('ApprovalReviewView', () => {
  it('요청 내용에 요청자가 고른 공개 범위를 읽기 전용으로 보여 준다', async () => {
    stubApi([
      {
        ...PENDING,
        accessScope: {
          companyWide: true,
          departments: ['영업1팀'],
          members: [{ memberId: 21, name: '김영희', department: '물류팀' }],
        },
      },
    ])
    const wrapper = await mountReview()

    const scope = wrapper.find('[data-testid="access-scope"]')
    expect(scope.element.previousElementSibling?.textContent).toBe('공개 범위')
    expect(scope.findAll('p').map((line) => line.text())).toEqual([
      '사내 전체',
      '부서: 영업1팀',
      '사용자: 김영희(물류팀)',
    ])
  })

  it('공개 범위가 없는 지난 요청은 「사내 전체」로 보여 준다', async () => {
    stubApi([PENDING])
    const wrapper = await mountReview()

    expect(wrapper.find('[data-testid="access-scope"]').text()).toBe('사내 전체')
  })

  it('요청 내용과 요청된 데이터 소스의 권한·신규 여부를 보여준다', async () => {
    const fetchMock = stubApi([PENDING])
    const wrapper = await mountReview()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/approvals/101',
      expect.objectContaining({ method: 'GET' }),
    )
    expect(wrapper.find('h1').text()).toBe('판매량 대시보드 1.3.8')
    expect(wrapper.text()).toContain('지역·기간 필터 추가')
    expect(wrapper.text()).toContain('업데이트')
    expect(wrapper.text()).toContain('데이터 +1')
    const items = wrapper.findAll('ul[aria-label="요청된 데이터 소스"] li')
    expect(items).toHaveLength(2)
    expect(items[0]!.text()).not.toContain('신규')
    expect(items[1]!.text()).toContain('신규')
    expect(items[1]!.text()).toContain('쓰기 권한')
    expect(items[1]!.text()).toContain('공용 PostgreSQL · ops.stock · 읽기 · 수정')
    expect(wrapper.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]').exists()).toBe(true)
  })

  it('공개된 버전과 같은 버전의 요청이면 공개 범위 · 사용 데이터만 심사한다고 안내 상자로 알린다', async () => {
    stubApi([{ ...PENDING, sameVersion: true }])
    const wrapper = await mountReview()

    const notice = wrapper.find('[data-testid="same-version-notice"]')
    expect(notice.classes()).toContain('notice-box--info')
    expect(notice.text()).toContain('코드는 공개된 버전과 같습니다')
    expect(notice.text()).toContain('공개 범위와 데이터 권한만 바꿉니다')
    expect(notice.text()).toContain('중지된 앱은 이 버전으로 다시 운영됩니다')
    expect(wrapper.text()).toContain('같은 버전(코드 변경 없음)')
  })

  it('버전이 바뀐 요청에는 같은 버전 안내를 두지 않는다', async () => {
    stubApi([{ ...PENDING, sameVersion: false }])
    const wrapper = await mountReview()

    expect(wrapper.find('[data-testid="same-version-notice"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('같은 버전')
  })

  it('판정은 승인과 보완 요청 두 가지이고 반려 버튼은 없다', async () => {
    stubApi([PENDING])
    const wrapper = await mountReview()

    const labels = wrapper.findAll('button').map((button) => button.text())
    expect(labels).toContain('승인')
    expect(labels).toContain('보완 요청')
    expect(labels).not.toContain('반려')
  })

  it('의견 없이 보완 요청하면 서버에 보내지 않고 의견을 적으라고 알린다', async () => {
    const fetchMock = stubApi([PENDING])
    const wrapper = await mountReview()

    await buttonByText(wrapper, '보완 요청').trigger('click')

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[role=alert]').text()).toBe('보완 요청은 의견을 적어야 합니다.')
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

  it('승인하면 바로 반영 중으로 바뀌어 스피너를 보여 주고, 반영을 마치면 승인으로 바꾼다', async () => {
    vi.useFakeTimers()
    try {
      const promoting = result({ status: 'PROMOTING' })
      stubApi(
        [PENDING, { ...PENDING, ...result({}), promotionStep: null }],
        jsonResponse(202, { data: promoting }),
      )
      const wrapper = await mountReview()

      await buttonByText(wrapper, '승인').trigger('click')
      await flushPromises()

      expect(wrapper.find('textarea').exists()).toBe(false)
      expect(wrapper.text()).toContain('승인됨 · 공개 전환 중')
      expect(wrapper.find('.x-spinner').exists()).toBe(true)
      expect(wrapper.text()).toContain('공개 주소와 데이터 권한에 승인을 반영하는 중입니다.')

      await vi.advanceTimersByTimeAsync(5000)
      await flushPromises()

      expect(wrapper.find('.x-spinner').exists()).toBe(false)
      expect(wrapper.text()).toContain('승인')
      expect(wrapper.text()).not.toContain('공개 전환 중')
    } finally {
      vi.useRealTimers()
    }
  })

  it('반영하지 못해 승인 대기로 되돌아오면 다시 승인하라고 알린다', async () => {
    vi.useFakeTimers()
    try {
      stubApi([PENDING, PENDING], jsonResponse(202, { data: result({ status: 'PROMOTING' }) }))
      const wrapper = await mountReview()

      await buttonByText(wrapper, '승인').trigger('click')
      await flushPromises()
      await vi.advanceTimersByTimeAsync(5000)
      await flushPromises()

      expect(wrapper.find('textarea').exists()).toBe(true)
      expect(wrapper.find('[role=alert]').text()).toContain(
        '승인을 반영하지 못해 승인 대기로 되돌렸습니다.',
      )
    } finally {
      vi.useRealTimers()
    }
  })

  it('응답을 받지 못했어도 판정이 저장됐으면 오류 없이 그 판정을 보여 준다', async () => {
    // 처음 상세는 승인 대기이고, 응답 없이 끊긴 승인 뒤에 다시 읽으면 서버가 저장한 판정(반영 중)입니다.
    const details = [
      PENDING,
      { ...PENDING, ...result({ status: 'PROMOTING' }), promotionStep: 'SWITCH_ROUTE' as const },
    ]
    const mock = stubApi(details)
    mock.mockImplementation(async (input, init) => {
      if (init?.method === 'POST') {
        throw new DOMException('signal timed out', 'TimeoutError')
      }
      return jsonResponse(200, { data: details.length > 1 ? details.shift() : details[0] })
    })
    const wrapper = await mountReview()

    await buttonByText(wrapper, '승인').trigger('click')
    await flushPromises()

    expect(wrapper.text()).not.toContain('판정을 저장하지 못했습니다')
    expect(wrapper.text()).toContain('승인됨 · 공개 전환 중')
  })

  it('응답을 받지 못했고 판정도 저장되지 않았으면 다시 시도하라고 알린다', async () => {
    const mock = stubApi([PENDING])
    mock.mockImplementation(async (input, init) => {
      if (init?.method === 'POST') {
        throw new TypeError('Failed to fetch')
      }
      return jsonResponse(200, { data: PENDING })
    })
    const wrapper = await mountReview()

    await buttonByText(wrapper, '승인').trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toBe(
      '판정을 저장하지 못했습니다. 다시 시도해 주세요.',
    )
    expect(wrapper.find('textarea').exists()).toBe(true)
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

  it('승인하는 사이 Trivy가 실패 기준에 해당한다고 나오면(409) 상세를 다시 불러와 승인 버튼을 막는다', async () => {
    stubApi(
      [PENDING, { ...PENDING, approvalBlock: 'TRIVY_FAIL' }],
      errorResponse(
        409,
        'ERR-APR-05',
        '보안 검사(Trivy)에서 실패 기준(고칠 버전이 있는 Critical·High)에 해당하는 취약점이 나와 승인할 수 없습니다.',
      ),
    )
    const wrapper = await mountReview()

    await buttonByText(wrapper, '승인').trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toContain('승인할 수 없습니다.')
    expect(buttonByText(wrapper, '승인').attributes('aria-disabled')).toBe('true')
    expect(wrapper.find('[data-testid="approval-block-reason"]').exists()).toBe(true)
    expect(wrapper.find('textarea').exists()).toBe(true)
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

  it('지난 반려 기록은 결과에 그대로 「반려」로 보여준다', async () => {
    stubApi([
      {
        ...PENDING,
        status: 'REJECTED',
        reviewer: { memberId: 2, name: '김승인' },
        reviewerComment: '사내 보안 정책에 맞지 않습니다.',
        closedAt: '2026-10-19T15:00:00+09:00',
      },
    ])
    const wrapper = await mountReview()

    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(wrapper.text()).toContain('반려')
    expect(wrapper.text()).toContain('사내 보안 정책에 맞지 않습니다.')
  })

  it('앱 DB 공개 전환이 실패하면 「승인되었으나 마이그레이션 실패로 거부됨」과 실패 사유를 보여준다', async () => {
    stubApi([
      {
        ...PENDING,
        status: 'PROMOTION_FAILED',
        reviewer: { memberId: 2, name: '김승인' },
        reviewerComment: null,
        closedAt: '2026-10-19T15:00:00+09:00',
        promotionStep: 'MIGRATE',
        promotionError: '마이그레이션(Flyway)이 새 공개 DB에서 실패했습니다(종료 코드 1).',
      },
    ])
    const wrapper = await mountReview()

    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(wrapper.text()).toContain('승인되었으나 거부됨')
    expect(wrapper.text()).toContain('승인되었으나 마이그레이션 실패로 거부됨')
    expect(wrapper.text()).toContain('종료 코드 1')
    expect(wrapper.text()).toContain('확인용 배포는 그대로입니다')
  })

  it('공개 전환 중이면 전환 중이라고 알린다', async () => {
    stubApi([
      {
        ...PENDING,
        status: 'PROMOTING',
        reviewer: { memberId: 2, name: '김승인' },
        reviewerComment: null,
        closedAt: '2026-10-19T15:00:00+09:00',
        promotionStep: 'CLONE',
      },
    ])
    const wrapper = await mountReview()

    expect(wrapper.text()).toContain('승인됨 · 공개 전환 중')
    expect(wrapper.text()).toContain('공개 DB를 복제 · 마이그레이션하고 새 버전을 띄우는 중입니다.')
    expect(wrapper.find('.x-spinner').exists()).toBe(true)
  })

  it('없는 요청이면 찾을 수 없다고 알린다', async () => {
    stubApi([])
    const wrapper = await mountReview(9999)

    expect(wrapper.find('h1').text()).toBe('요청을 찾을 수 없습니다')
  })
})
