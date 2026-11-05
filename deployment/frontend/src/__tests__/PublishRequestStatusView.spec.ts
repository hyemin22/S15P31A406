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

import type { TrivyResult } from '../api/approval'
import type { PublishRequestDetail } from '../api/publishRequest'
import type { PublishSecurityScan } from '../api/securityScan'
import { imageVersion } from '../api/publishRequest'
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

const NOT_RUN_SCAN: PublishSecurityScan = {
  publishRequestId: 12,
  projectId: 3,
  requestStatus: 'CANCELED',
  state: 'NOT_RUN',
  result: null,
}

const TRIVY_FAIL: TrivyResult = {
  status: 'FAIL',
  scanId: '0123456789abcdef0123456789abcdef',
  scannedAt: '2026-11-04T15:00:00+09:00',
  trivyVersion: '0.76.1',
  dbUpdatedAt: '2026-11-04T06:00:00+09:00',
  summary: { CRITICAL: 0, HIGH: 1, MEDIUM: 0, LOW: 0, UNKNOWN: 0 },
  findings: [
    {
      id: 'CVE-2026-0001',
      severity: 'HIGH',
      target: 'frontend/package-lock.json',
      package: 'example-lib',
      installedVersion: '1.2.0',
      fixedVersion: '1.2.1',
      title: '원격 코드 실행',
      blocking: true,
    },
  ],
  buildUrl: null,
  error: null,
}

/** 보안 검사 결과(DEP-18) 응답을 차례로 줍니다. 응답이 바닥나면 마지막 응답을 계속 줍니다. */
function scanResponses(...scans: Array<PublishSecurityScan | Response>) {
  return vi.fn<typeof fetch>(async () => {
    const next = scans.length > 1 ? scans.shift()! : scans[0]!
    return next instanceof Response ? next.clone() : jsonResponse(200, { data: next })
  })
}

/**
 * 보안 검사 결과(DEP-18) 요청은 scanMock이 받고, 나머지(DEP-14, DEP-05)는 fetchMock이 받습니다.
 * 기존 테스트가 요청 상세 · 취소의 호출 순서와 횟수를 그대로 보도록 나눕니다.
 */
async function mountStatus(
  fetchMock: ReturnType<typeof vi.fn<typeof fetch>>,
  scanMock: ReturnType<typeof vi.fn<typeof fetch>> = scanResponses(NOT_RUN_SCAN),
) {
  vi.stubGlobal(
    'fetch',
    vi.fn<typeof fetch>((input, init) =>
      String(input).endsWith('/security-scan') ? scanMock(input, init) : fetchMock(input, init),
    ),
  )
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
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

describe('PublishRequestStatusView 보안 검사(DEP-18)', () => {
  it('실패 기준에 해당하는 취약점이 있으면 승인받을 수 없으니 취소하고 고치라고 알리고 취약점을 보여 준다', async () => {
    const scanMock = scanResponses({
      ...NOT_RUN_SCAN,
      requestStatus: 'PENDING',
      state: 'DONE',
      result: TRIVY_FAIL,
    })
    const wrapper = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: PENDING })),
      scanMock,
    )

    expect(scanMock).toHaveBeenCalledWith(
      '/api/v1/publish-requests/12/security-scan',
      expect.objectContaining({ method: 'GET' }),
    )
    const card = wrapper.get('[data-testid="publish-security-scan"]')
    expect(card.text()).toContain('보안 검사(Trivy)')
    expect(card.text()).toContain('실패 기준 해당')
    const notice = card.get('[data-testid="publish-scan-blocking-notice"]')
    expect(notice.text()).toContain('승인받을 수 없는 취약점 1건')
    expect(notice.text()).toContain('요청을 취소하고 의존성을 고칠 버전 이상으로 올린 뒤')
    expect(card.text()).toContain('CVE-2026-0001')
    expect(card.text()).toContain('example-lib')
    expect(card.text()).toContain('1.2.0 → 1.2.1')
    expect(card.text()).toContain('실패 기준')
    expect(card.find('a').exists()).toBe(false)
  })

  it('검사 중이면 안내하고, 10초마다 다시 읽어 결과가 나오면 보여 준다', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    const running = {
      ...NOT_RUN_SCAN,
      requestStatus: 'PENDING' as const,
      state: 'RUNNING' as const,
    }
    const scanMock = scanResponses(running, {
      ...running,
      state: 'DONE',
      result: { ...TRIVY_FAIL, status: 'PASS', summary: {}, findings: [] },
    })
    const wrapper = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: PENDING })),
      scanMock,
    )

    const card = () => wrapper.get('[data-testid="publish-security-scan"]')
    expect(card().text()).toContain('검사 중')
    expect(card().text()).toContain('취약점을 검사하는 중입니다')

    await vi.advanceTimersByTimeAsync(10000)
    await flushPromises()

    expect(scanMock).toHaveBeenCalledTimes(2)
    expect(card().text()).toContain('취약점 없음')
    expect(card().text()).toContain('알려진 취약점이 없습니다.')
    await vi.advanceTimersByTimeAsync(30000)
    expect(scanMock).toHaveBeenCalledTimes(2)
  })

  it('검사하지 못했으면 이유를 보여 주고 승인자가 다시 검사한다고 알린다', async () => {
    const wrapper = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: PENDING })),
      scanResponses({
        ...NOT_RUN_SCAN,
        requestStatus: 'PENDING',
        state: 'DONE',
        result: {
          ...TRIVY_FAIL,
          status: 'ERROR',
          summary: {},
          findings: [],
          error: '취약점 DB를 받지 못했습니다.',
        },
      }),
    )

    const card = wrapper.get('[data-testid="publish-security-scan"]')
    expect(card.text()).toContain('검사하지 못함')
    expect(card.text()).toContain('취약점 DB를 받지 못했습니다.')
    expect(card.text()).toContain('승인자가 다시 검사합니다')
    expect(card.findAll('button')).toHaveLength(0)
  })

  it('결과를 볼 수 없는 사람(ERR-COMMON-03)에게는 카드를 그리지 않는다', async () => {
    const wrapper = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: PENDING })),
      scanResponses(
        jsonResponse(403, {
          error: { code: 'ERR-COMMON-03', message: '요청한 자원에 대한 접근 권한이 없습니다.' },
        }),
      ),
    )

    expect(wrapper.find('[data-testid="publish-security-scan"]').exists()).toBe(false)
    expect(wrapper.find('[role=alert]').exists()).toBe(false)
  })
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
      vi
        .fn<typeof fetch>()
        .mockResolvedValue(jsonResponse(200, { data: { ...PENDING, sameVersion: true } })),
    )
    const notice = same.find('[data-testid="same-version-notice"]')
    expect(notice.text()).toContain('코드는 공개된 버전과 같습니다')
    expect(notice.text()).toContain('공개 범위 · 사용 데이터만 바뀌어 심사합니다.')

    const updated = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(jsonResponse(200, { data: PENDING })),
    )
    expect(updated.find('[data-testid="same-version-notice"]').exists()).toBe(false)
  })

  it('기획서 보안 검사가 FAIL이면 요청은 접수되었고 승인자가 함께 볼 기능이라고 알린다', async () => {
    const failed = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(
        jsonResponse(200, {
          data: {
            ...PENDING,
            ragResult: {
              status: 'FAIL',
              failedFeatures: [
                {
                  name: '고객 명단 내려받기',
                  verdict: 'FAIL',
                  description: '명단 전체를 내려받습니다.',
                  suggestion: '필요한 열만 내려받게 합니다.',
                  citations: ['개인정보 처리 지침 - 내려받기 (governance/privacy.md)'],
                },
              ],
            },
          },
        }),
      ),
    )
    const notice = failed.find('[data-testid="rag-fail"]')
    expect(notice.text()).toContain('승인자가 함께 볼 항목이 있습니다')
    expect(notice.text()).toContain('공개 요청은 접수되었습니다.')
    expect(notice.text()).toContain('고객 명단 내려받기')
    expect(notice.text()).toContain('수정 제안: 필요한 열만 내려받게 합니다.')

    const passed = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(
        jsonResponse(200, {
          data: { ...PENDING, ragResult: { status: 'PASS', failedFeatures: [] } },
        }),
      ),
    )
    expect(passed.find('[data-testid="rag-fail"]').exists()).toBe(false)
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

  it('볼 권한이 없으면 누가 볼 수 있는지 알린다', async () => {
    const wrapper = await mountStatus(
      vi.fn<typeof fetch>().mockResolvedValue(
        jsonResponse(403, {
          error: { code: 'ERR-COMMON-03', message: '요청한 자원에 대한 접근 권한이 없습니다.' },
        }),
      ),
    )

    expect(wrapper.find('h1').text()).toBe('이 공개 요청을 볼 수 없습니다')
    expect(wrapper.text()).toContain('요청한 사람, 앱 담당자, 승인자, 관리자만 볼 수 있습니다.')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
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
