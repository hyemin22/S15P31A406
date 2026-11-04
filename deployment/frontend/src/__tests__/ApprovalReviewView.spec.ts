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
import type { RagResult, RagResultFeature } from '../api/ragResult'
import { formatDateTime } from '../lib/format'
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
  })

  it('없는 요청이면 찾을 수 없다고 알린다', async () => {
    stubApi([])
    const wrapper = await mountReview(9999)

    expect(wrapper.find('h1').text()).toBe('요청을 찾을 수 없습니다')
  })
})

describe('ApprovalReviewView 거버넌스 보안 검사', () => {
  const FAIL_FEATURE: RagResultFeature = {
    name: '직원 연락처 엑셀 내보내기',
    verdict: 'FAIL',
    description: '개인정보를 파일로 내보내는데 접근 권한 제한이 없습니다.',
    suggestion: '내보내기를 담당자 권한으로 제한하세요.',
    citations: ['개인정보의 안전성 확보조치 기준 - 접근 권한의 관리 (고시)'],
  }
  const PASS_FEATURE: RagResultFeature = {
    name: '판매량 조회',
    verdict: 'PASS',
    description: null,
    suggestion: null,
    citations: [],
  }
  const PASSED: RagResult = {
    status: 'PASS',
    checkedAt: '2026-10-20T09:00:05+09:00',
    commitSha: 'abc1234',
    features: [PASS_FEATURE],
  }

  async function mountWithResult(ragResult: RagResult | null) {
    stubApi([{ ...PENDING, ragResult }])
    const wrapper = await mountReview()
    const card = wrapper.find('[data-testid="rag-result"]')
    return { wrapper, card }
  }

  it('FAIL이면 맨 위에 경고를 두고, FAIL 기능의 설명 · 수정 제안 · 근거와 통과한 기능 수를 보여 준다', async () => {
    const { wrapper, card } = await mountWithResult({
      ...PASSED,
      status: 'FAIL',
      features: [PASS_FEATURE, FAIL_FEATURE, { ...PASS_FEATURE, name: '공지 보기' }],
    })

    expect(wrapper.text()).toContain('거버넌스 보안 검사')
    const notice = card.find('[data-testid="rag-result-fail"]')
    expect(notice.classes()).toContain('notice-box--warning')
    expect(notice.text()).toBe('보안 검사에서 확인이 필요한 기능이 있어 승인자가 함께 봅니다.')
    expect(card.text()).toContain('공개 여부는 승인자가 정합니다')
    expect(card.text()).toContain(`검사 시각 ${formatDateTime(PASSED.checkedAt)}`)
    const features = card.findAll('[data-testid="rag-result-feature"]')
    expect(features).toHaveLength(1)
    expect(features[0]!.text()).toContain('직원 연락처 엑셀 내보내기')
    expect(features[0]!.text()).toContain('접근 권한 제한이 없습니다')
    expect(features[0]!.text()).toContain('수정 제안 내보내기를 담당자 권한으로 제한하세요.')
    expect(features[0]!.text()).toContain(
      '근거: 개인정보의 안전성 확보조치 기준 - 접근 권한의 관리 (고시)',
    )
    expect(card.text()).toContain('확인할 점이 없는 기능 2개')
    expect(card.text()).not.toContain('판매량 조회')
  })

  it('FAIL이어도 승인 버튼을 막지 않는다', async () => {
    const { wrapper } = await mountWithResult({
      ...PASSED,
      status: 'FAIL',
      features: [FAIL_FEATURE],
    })

    const approve = wrapper.findAll('button').find((button) => button.text() === '승인')
    expect(approve?.attributes('disabled')).toBeUndefined()
  })

  it('AI가 만든 글은 HTML로 해석하지 않고 글자로 보여 준다', async () => {
    const { card } = await mountWithResult({
      ...PASSED,
      status: 'FAIL',
      features: [{ ...FAIL_FEATURE, description: '<b>굵게</b> <img src=x onerror=alert(1)>' }],
    })

    expect(card.find('b').exists()).toBe(false)
    expect(card.find('img').exists()).toBe(false)
    expect(card.text()).toContain('<b>굵게</b>')
  })

  it('PASS면 경고 없이 「확인이 필요한 기능이 없습니다」를 보여 준다', async () => {
    const { card } = await mountWithResult(PASSED)

    expect(card.find('[data-testid="rag-result-fail"]').exists()).toBe(false)
    expect(card.text()).toContain('확인이 필요한 기능이 없습니다.')
    expect(card.text()).toContain('확인할 점이 없는 기능 1개')
    expect(card.findAll('[data-testid="rag-result-feature"]')).toHaveLength(0)
  })

  it('검사할 기능이 없으면 따로 알린다', async () => {
    const { card } = await mountWithResult({ ...PASSED, features: [] })

    expect(card.text()).toContain('기획서에서 검사할 기능을 찾지 못했습니다.')
    expect(card.text()).not.toContain('확인이 필요한 기능이 없습니다.')
  })

  it('보안 검사를 하지 않은 요청이면 짧게 알린다', async () => {
    const { card } = await mountWithResult(null)

    expect(card.text()).toBe('보안 검사를 하지 않은 요청입니다.')
  })
})
