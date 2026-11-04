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

import type { PublishRequestDetail } from '../api/publishRequest'
import { imageVersion } from '../api/publishRequest'
import type { RagResult } from '../api/ragResult'
import router from '../router'
import PublishRequestStatusView from '../views/PublishRequestStatusView.vue'

const PENDING: PublishRequestDetail = {
  publishRequestId: 12,
  projectId: 3,
  projectName: '판매량 대시보드',
  status: 'PENDING',
  imageName: 'gscode/sales-dashboard:1.3.8',
  changeLog: '지역·기간 필터 추가',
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
  requester: { memberId: 11, name: '홍길동' },
  reviewer: null,
  reviewerComment: null,
  requestedAt: '2026-10-13T11:02:00+09:00',
  closedAt: null,
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  devServiceUrl: 'https://sales-dashboard.dev.gscode.co.kr',
}

const CANCELED: PublishRequestDetail = {
  ...PENDING,
  status: 'CANCELED',
  closedAt: '2026-10-13T12:30:00+09:00',
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

async function mountStatus(fetchMock: ReturnType<typeof vi.fn<typeof fetch>>) {
  vi.stubGlobal('fetch', fetchMock)
  const wrapper = mount(PublishRequestStatusView, {
    props: { publishRequestId: 12 },
    global: { plugins: [router] },
  })
  await flushPromises()
  return wrapper
}

function buttonByText(wrapper: Awaited<ReturnType<typeof mountStatus>>, text: string) {
  const button = wrapper.findAll('button').find((b) => b.text() === text)
  if (!button) {
    throw new Error(`${text} 버튼이 없습니다.`)
  }
  return button
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('PublishRequestStatusView', () => {
  it('제출 내용에 고른 공개 범위(사내 전체 · 부서 · 사용자(부서))를 읽기 전용으로 보여 준다', async () => {
    const wrapper = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(
        jsonResponse(200, {
          data: {
            ...PENDING,
            accessScope: {
              companyWide: false,
              departments: ['영업1팀', '재무팀'],
              members: [
                { memberId: 21, name: '김영희', department: '물류팀' },
                { memberId: 22, name: '이철수', department: null },
              ],
            },
          },
        }),
      ),
    )

    const scope = wrapper.find('[data-testid="access-scope"]')
    expect(scope.element.previousElementSibling?.textContent).toBe('공개 범위')
    expect(scope.findAll('p').map((line) => line.text())).toEqual([
      '부서: 영업1팀, 재무팀',
      '사용자: 김영희(물류팀), 이철수',
    ])
    expect(scope.find('input').exists()).toBe(false)
  })

  it('공개된 버전과 같은 버전의 요청이면 공개 범위 · 사용 데이터만 심사한다고 알린다', async () => {
    const same = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(
        jsonResponse(200, { data: { ...PENDING, sameVersion: true } }),
      ),
    )
    const notice = same.find('[data-testid="same-version-notice"]')
    expect(notice.text()).toContain('코드는 공개된 버전과 같습니다')
    expect(notice.text()).toContain('공개 범위 · 사용 데이터만 바뀌어 심사합니다.')

    const updated = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: PENDING })),
    )
    expect(updated.find('[data-testid="same-version-notice"]').exists()).toBe(false)
  })

  it('공개 범위가 없는 지난 요청과 사내 전체만 고른 요청은 「사내 전체」로 보여 준다', async () => {
    const legacy = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: PENDING })),
    )
    expect(legacy.find('[data-testid="access-scope"]').text()).toBe('사내 전체')

    const companyWide = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(
        jsonResponse(200, {
          data: { ...PENDING, accessScope: { companyWide: true, departments: [], members: [] } },
        }),
      ),
    )
    expect(companyWide.find('[data-testid="access-scope"]').text()).toBe('사내 전체')
  })

  it('승인 대기 중인 요청은 심사 중 단계와 확인용 주소, 요청 취소 버튼을 보여준다', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: PENDING }))
    const wrapper = await mountStatus(fetchMock)

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/publish-requests/12',
      expect.objectContaining({ method: 'GET' }),
    )
    expect(wrapper.find('h1').text()).toBe('공개 요청 현황')
    expect(wrapper.text()).toContain('판매량 대시보드 · 버전 1.3.8 · 10.13 11:02')
    expect(wrapper.find('[aria-current=step]').text()).toContain('심사 중')
    expect(wrapper.text()).toContain('일별 판매 실적')
    expect(wrapper.find('a[href="https://sales-dashboard.dev.gscode.co.kr"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('아직 없습니다.')
    expect(buttonByText(wrapper, '요청 취소').exists()).toBe(true)
  })

  it('제목 위에 앱 만들기 › 앱 이름 › 공개 요청 현황 위치를 보여 준다', async () => {
    const wrapper = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: PENDING })),
    )

    const nav = wrapper.find('nav[aria-label="위치"]')
    expect(nav.findAll('a').map((link) => [link.text(), link.attributes('href')])).toEqual([
      ['앱 만들기', '/dashboard'],
      ['판매량 대시보드', '/apps/3'],
    ])
    expect(nav.text()).toBe('앱 만들기판매량 대시보드공개 요청 현황')
  })

  it('요청을 받기 전에는 위치 표시를 그리지 않고, 못 받으면 앱 만들기만 잇는다', async () => {
    const pending = await mountStatus(vi.fn<typeof fetch>(() => new Promise<Response>(() => {})))
    expect(pending.find('nav[aria-label="위치"]').exists()).toBe(false)

    const failed = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(
        jsonResponse(500, {
          error: { code: 'ERR-COMMON-05', message: '서버 오류가 발생했습니다.' },
        }),
      ),
    )
    expect(failed.find('h1').text()).toBe('공개 요청 현황')
    const nav = failed.find('nav[aria-label="위치"]')
    expect(nav.findAll('a').map((link) => link.attributes('href'))).toEqual(['/dashboard'])
    expect(nav.text()).toBe('앱 만들기공개 요청 현황')
  })

  it('요청 취소는 한 번 더 확인한 뒤 보내고, 취소된 결과를 보여준다', async () => {
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(jsonResponse(200, { data: PENDING }))
      .mockResolvedValueOnce(jsonResponse(200, { data: CANCELED }))
    const wrapper = await mountStatus(fetchMock)

    await buttonByText(wrapper, '요청 취소').trigger('click')
    expect(fetchMock).toHaveBeenCalledTimes(1)
    await buttonByText(wrapper, '취소하기').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenLastCalledWith(
      '/api/v1/publish-requests/12/cancel',
      expect.objectContaining({ method: 'POST', body: undefined }),
    )
    const review = wrapper.findAll('ol li')[1]!
    expect(review.text()).toContain('요청 취소')
    expect(review.text()).toContain('10.13 12:30')
    expect(wrapper.text()).toContain('요청을 취소해 심사하지 않았습니다.')
    expect(wrapper.findAll('button')).toHaveLength(0)
  })

  it('돌아가기를 누르면 취소하지 않는다', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: PENDING }))
    const wrapper = await mountStatus(fetchMock)

    await buttonByText(wrapper, '요청 취소').trigger('click')
    await buttonByText(wrapper, '돌아가기').trigger('click')

    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(buttonByText(wrapper, '요청 취소').exists()).toBe(true)
  })

  it('승인자가 먼저 판정했으면(ERR-DEP-05) 다시 불러와 판정 결과를 보여준다', async () => {
    const approved: PublishRequestDetail = {
      ...PENDING,
      status: 'APPROVED',
      reviewer: { memberId: 2, name: '김승인' },
      reviewerComment: '확인했습니다.',
      closedAt: '2026-10-13T12:00:00+09:00',
    }
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(jsonResponse(200, { data: PENDING }))
      .mockResolvedValueOnce(
        jsonResponse(409, {
          error: { code: 'ERR-DEP-05', message: '승인 전인 배포 요청만 취소할 수 있습니다.' },
        }),
      )
      .mockResolvedValueOnce(jsonResponse(200, { data: approved }))
    const wrapper = await mountStatus(fetchMock)

    await buttonByText(wrapper, '요청 취소').trigger('click')
    await buttonByText(wrapper, '취소하기').trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=status]').text()).toBe('승인 전인 배포 요청만 취소할 수 있습니다.')
    expect(wrapper.text()).toContain('확인했습니다.')
    expect(wrapper.find('a[href="https://sales-dashboard.gscode.co.kr"]').exists()).toBe(true)
    expect(wrapper.findAll('button')).toHaveLength(0)
  })

  it('그 밖의 오류는 메시지를 보여주고 요청 취소 버튼을 남긴다', async () => {
    const fetchMock = vi
      .fn<typeof fetch>()
      .mockResolvedValueOnce(jsonResponse(200, { data: PENDING }))
      .mockResolvedValueOnce(
        jsonResponse(403, {
          error: { code: 'ERR-COMMON-03', message: '요청한 자원에 대한 접근 권한이 없습니다.' },
        }),
      )
    const wrapper = await mountStatus(fetchMock)

    await buttonByText(wrapper, '요청 취소').trigger('click')
    await buttonByText(wrapper, '취소하기').trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toBe('요청한 자원에 대한 접근 권한이 없습니다.')
    expect(buttonByText(wrapper, '요청 취소').exists()).toBe(true)
  })

  it('요청한 데이터 소스의 종류·권한과 신규·쓰기 권한을 보여준다', async () => {
    const approved: PublishRequestDetail = {
      ...PENDING,
      status: 'APPROVED',
      reviewer: { memberId: 2, name: '김승인' },
      reviewerComment: '확인했습니다.',
      closedAt: '2026-10-13T12:00:00+09:00',
    }
    const wrapper = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: approved })),
    )

    const items = wrapper.findAll('ul[aria-label="요청한 데이터 소스"] li')
    expect(items).toHaveLength(2)
    expect(items[0]!.text()).not.toContain('신규')
    expect(items[0]!.text()).toContain('Athena 테이블 · mart.sales_daily · 읽기')
    expect(items[1]!.text()).toContain('신규')
    expect(items[1]!.text()).toContain('쓰기 권한')
  })

  it('없는 요청이면 찾을 수 없다고 알린다', async () => {
    const wrapper = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(
        jsonResponse(404, {
          error: { code: 'ERR-DEP-01', message: '요청한 배포 요청을 찾을 수 없습니다.' },
        }),
      ),
    )

    expect(wrapper.find('h1').text()).toBe('요청을 찾을 수 없습니다')
    expect(wrapper.findAll('nav[aria-label="위치"] a').map((link) => link.text())).toEqual([
      '앱 만들기',
    ])
  })
})

describe('PublishRequestStatusView 거버넌스 보안 검사', () => {
  const FAILED: RagResult = {
    status: 'FAIL',
    checkedAt: '2026-10-13T11:02:05+09:00',
    commitSha: 'abc1234',
    features: [
      { name: '판매량 조회', verdict: 'PASS', description: null, suggestion: null, citations: [] },
      {
        name: '직원 연락처 엑셀 내보내기',
        verdict: 'FAIL',
        description: '개인정보를 파일로 내보내는데 접근 권한 제한이 없습니다.',
        suggestion: null,
        citations: [],
      },
    ],
  }

  async function mountWithResult(ragResult: RagResult | null) {
    const wrapper = await mountStatus(
      vi
        .fn<typeof fetch>()
        .mockResolvedValue(jsonResponse(200, { data: { ...PENDING, ragResult } })),
    )
    return wrapper.find('[data-testid="rag-result"]')
  }

  it('FAIL이면 승인자가 함께 본다고 알리고, FAIL 기능과 통과한 기능 수를 보여 준다', async () => {
    const card = await mountWithResult(FAILED)

    expect(card.find('[data-testid="rag-result-fail"]').text()).toBe(
      '보안 검사에서 확인이 필요한 기능이 있어 승인자가 함께 봅니다.',
    )
    expect(card.text()).toContain('AI가 회사 보안 문서를 근거로 만든 결과입니다')
    const features = card.findAll('[data-testid="rag-result-feature"]')
    expect(features).toHaveLength(1)
    expect(features[0]!.text()).toContain('직원 연락처 엑셀 내보내기')
    expect(card.text()).not.toContain('수정 제안')
    expect(card.text()).toContain('확인할 점이 없는 기능 1개')
  })

  it('PASS면 「확인이 필요한 기능이 없습니다」를 보여 준다', async () => {
    const card = await mountWithResult({
      ...FAILED,
      status: 'PASS',
      features: [FAILED.features[0]!],
    })

    expect(card.find('[data-testid="rag-result-fail"]').exists()).toBe(false)
    expect(card.text()).toContain('확인이 필요한 기능이 없습니다.')
  })

  it('검사할 기능이 없으면 따로 알린다', async () => {
    const card = await mountWithResult({ ...FAILED, status: 'PASS', features: [] })

    expect(card.text()).toContain('기획서에서 검사할 기능을 찾지 못했습니다.')
  })

  it('보안 검사를 하지 않은 요청이면 짧게 알린다', async () => {
    const card = await mountWithResult(null)

    expect(card.text()).toBe('보안 검사를 하지 않은 요청입니다.')
  })
})

describe('imageVersion', () => {
  it('이미지 태그를 버전으로 쓴다', () => {
    expect(imageVersion('gscode/sales-dashboard:1.3.8')).toBe('1.3.8')
    expect(imageVersion('registry.example.com:5000/app')).toBe('registry.example.com:5000/app')
    expect(
      imageVersion(
        'host.docker.internal:18084/apps/e2e-oil-3@sha256:391574412cc74c420be5fbf59ac753cbf4a73c04cf333e719227fce3a81298d6',
      ),
    ).toBe('sha256:391574412cc7')
  })
})
