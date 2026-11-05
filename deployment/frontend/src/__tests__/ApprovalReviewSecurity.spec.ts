// 승인 상세의 공개 요청 보안 검사(Trivy · 거버넌스 RAG) 결과와 승인 조건(ADR 0047) 화면 테스트입니다.
vi.mock('@/auth/runtime', () => ({
  getSession: () => ({
    ensure: async () => {},
    getAccessToken: () => 'test-access-token',
    invalidate: vi.fn<() => void>(),
    info: { value: { roles: ['REVIEWER'] } },
  }),
}))

import { afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'

import type { ApprovalDetail, TrivyResult } from '../api/approval'
import type { RagResult } from '../api/publishRequest'
import router from '../router'
import ApprovalReviewView from '../views/ApprovalReviewView.vue'

const TRIVY_FAIL: TrivyResult = {
  status: 'FAIL',
  scanId: '0123456789abcdef0123456789abcdef',
  scannedAt: '2026-11-04T15:00:00+09:00',
  trivyVersion: '0.58.0',
  dbUpdatedAt: '2026-11-04T06:00:00+09:00',
  summary: { CRITICAL: 0, HIGH: 1, MEDIUM: 1, LOW: 0, UNKNOWN: 0 },
  findings: [
    {
      id: 'CVE-2026-0002',
      severity: 'MEDIUM',
      target: 'frontend/package-lock.json',
      package: 'other-lib',
      installedVersion: '2.0.0',
      fixedVersion: null,
      title: '경고 취약점',
      blocking: false,
    },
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
  buildUrl: 'https://jenkins.example.com/job/gscode-security-scan/3/',
  error: null,
}

const RAG_FAIL: RagResult = {
  status: 'FAIL',
  checkedAt: '2026-11-04T14:58:00+09:00',
  commitSha: 'head0000000000000000000000000000000000000',
  features: [
    {
      name: '고객 명단 내려받기',
      verdict: 'FAIL',
      description: '명단 전체를 내려받습니다.',
      suggestion: '필요한 열만 내려받게 합니다.',
      citations: ['개인정보 처리 지침 - 내려받기 (governance/privacy.md)'],
    },
    {
      name: '판매 차트',
      verdict: 'PASS',
      description: '집계만 봅니다.',
      suggestion: null,
      citations: [],
    },
  ],
}

const PENDING: ApprovalDetail = {
  publishRequestId: 101,
  projectId: 1,
  projectName: '고객 대시보드',
  imageName: 'gscode/customer:1.0.0',
  changeLog: '고객 명단 내려받기 추가',
  requester: { memberId: 11, name: '홍길동' },
  firstRelease: true,
  dataSources: [],
  status: 'PENDING',
  requestedAt: '2026-11-04T14:58:00+09:00',
  reviewer: null,
  reviewerComment: null,
  closedAt: null,
  serviceUrl: 'https://customer.gscode.co.kr',
  devServiceUrl: 'https://customer.dev.gscode.co.kr',
  trivyResult: null,
  ragResult: null,
  approvalBlock: 'TRIVY_RUNNING',
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

/** 상세(APR-02)는 [details]를 차례로(마지막 것은 계속) 돌려주고, POST는 [post]를 돌려줍니다. */
function stubApi(details: ApprovalDetail[], post?: Response) {
  const queue = [...details]
  const mock = vi.fn<typeof fetch>(async (_input, init) => {
    if (init?.method === 'POST') {
      return post ?? jsonResponse(500, { error: { code: 'ERR-COMMON-05', message: '예상 밖' } })
    }
    const detail = queue.length > 1 ? queue.shift()! : queue[0]
    return jsonResponse(200, { data: detail })
  })
  vi.stubGlobal('fetch', mock)
  return mock
}

async function mountReview() {
  const wrapper = mount(ApprovalReviewView, {
    props: { publishRequestId: 101 },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

afterEach(() => {
  vi.unstubAllGlobals()
  document.body.innerHTML = ''
})

describe('ApprovalReviewView 보안 검사', () => {
  it('Trivy 검사 중이면 승인 버튼을 막고 이유를 보여 주며 보완 요청은 할 수 있다', async () => {
    const fetchMock = stubApi([PENDING])
    const wrapper = await mountReview()

    expect(wrapper.find('[data-testid="trivy-result"]').text()).toContain(
      '취약점을 검사하는 중입니다',
    )
    expect(wrapper.find('[data-testid="approval-block-reason"]').text()).toBe(
      '보안 검사(Trivy)가 끝나야 승인할 수 있습니다.',
    )
    const approve = wrapper.findAll('button').find((b) => b.text() === '승인')!
    expect(approve.attributes('aria-disabled')).toBe('true')
    await approve.trigger('click')
    await flushPromises()
    expect(fetchMock).not.toHaveBeenCalledWith('/api/v1/approvals/101/approve', expect.anything())
    const requestChanges = wrapper.findAll('button').find((b) => b.text() === '보완 요청')!
    expect(requestChanges.attributes('disabled')).toBeUndefined()
    wrapper.unmount()
  })

  it('실패 기준에 해당하는 취약점과 RAG FAIL 기능을 눈에 띄게 보여 주고, Trivy가 실패 기준에 해당하면 승인 버튼을 막는다', async () => {
    const fetchMock = stubApi([
      { ...PENDING, trivyResult: TRIVY_FAIL, ragResult: RAG_FAIL, approvalBlock: 'TRIVY_FAIL' },
    ])
    const wrapper = await mountReview()

    const trivy = wrapper.find('[data-testid="trivy-result"]')
    expect(trivy.find('[data-testid="trivy-blocking-notice"]').text()).toContain(
      '실패 기준에 해당하는 취약점 1건',
    )
    // 실패 기준 해당을 먼저 보여 줍니다.
    const rows = trivy.findAll('tbody tr')
    expect(rows[0]!.text()).toContain('CVE-2026-0001')
    expect(rows[0]!.text()).toContain('실패 기준')
    expect(rows[0]!.text()).toContain('1.2.0 → 1.2.1')
    expect(rows[1]!.text()).toContain('고칠 버전 없음')
    // Jenkins는 플랫폼 개발자만 접속할 수 있으므로 승인자에게 빌드 기록 링크를 보여 주지 않습니다(S15P31A406-514).
    expect(trivy.text()).not.toContain('Jenkins')
    expect(trivy.find('a[href*="jenkins"]').exists()).toBe(false)

    const rag = wrapper.find('[data-testid="rag-result"]')
    expect(rag.find('[data-testid="rag-fail-notice"]').text()).toContain(
      '승인 전에 확인이 필요한 기능 1개',
    )
    expect(rag.text()).toContain('고객 명단 내려받기')
    expect(rag.text()).toContain('필요한 열만 내려받게 합니다.')
    expect(rag.text()).toContain('개인정보 처리 지침 - 내려받기 (governance/privacy.md)')
    expect(rag.text()).toContain('통과한 기능: 판매 차트')

    expect(wrapper.get('[data-testid="approval-block-reason"]').text()).toBe(
      '보안 검사(Trivy)에서 실패 기준에 해당하는 취약점이 나와 승인할 수 없습니다. 보완 요청으로 버전을 올리게 해 주세요.',
    )
    const approve = wrapper.findAll('button').find((b) => b.text() === '승인')!
    expect(approve.attributes('aria-disabled')).toBe('true')
    await approve.trigger('click')
    await flushPromises()
    expect(fetchMock).not.toHaveBeenCalledWith('/api/v1/approvals/101/approve', expect.anything())
    const requestChanges = wrapper.findAll('button').find((b) => b.text() === '보완 요청')!
    expect(requestChanges.attributes('disabled')).toBeUndefined()
    // 다시 검사해도 같은 결과라 「보안 검사 다시 하기」를 두지 않습니다.
    expect(wrapper.findAll('button').some((b) => b.text() === '보안 검사 다시 하기')).toBe(false)
    expect(wrapper.text()).toContain('실패 기준 해당')
    expect(wrapper.text()).toContain('확인 필요')
    wrapper.unmount()
  })

  it('RAG가 FAIL이어도 Trivy가 실패 기준에 해당하지 않으면 승인할 수 있다', async () => {
    stubApi([
      {
        ...PENDING,
        trivyResult: { ...TRIVY_FAIL, status: 'WARN', findings: [] },
        ragResult: RAG_FAIL,
        approvalBlock: null,
      },
    ])
    const wrapper = await mountReview()

    expect(wrapper.find('[data-testid="approval-block-reason"]').exists()).toBe(false)
    const approve = wrapper.findAll('button').find((b) => b.text() === '승인')!
    expect(approve.attributes('aria-disabled')).toBeUndefined()
    expect(wrapper.text()).toContain('확인 필요')
  })

  it('검사하지 못했으면(ERROR) 이유와 「보안 검사 다시 하기」를 보여 주고, 누르면 다시 검사한 뒤 상세를 다시 읽는다', async () => {
    const error: ApprovalDetail = {
      ...PENDING,
      trivyResult: {
        ...TRIVY_FAIL,
        status: 'ERROR',
        findings: [],
        summary: {},
        error: '보안 검사를 시작하지 못했습니다(Job 실행 실패).',
      },
      approvalBlock: 'TRIVY_ERROR',
    }
    const fetchMock = stubApi(
      [error, PENDING],
      jsonResponse(202, { data: { publishRequestId: 101, trivyResult: null, ragResult: null } }),
    )
    const wrapper = await mountReview()

    expect(wrapper.find('[data-testid="trivy-result"]').text()).toContain(
      '보안 검사를 시작하지 못했습니다(Job 실행 실패).',
    )
    expect(wrapper.find('[data-testid="approval-block-reason"]').text()).toContain(
      '다시 검사해 결과를 받아 주세요.',
    )

    await wrapper
      .findAll('button')
      .find((b) => b.text() === '보안 검사 다시 하기')!
      .trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/approvals/101/security-scan',
      expect.objectContaining({ method: 'POST' }),
    )
    expect(wrapper.text()).toContain('보안 검사를 다시 시작했습니다.')
    expect(wrapper.find('[data-testid="trivy-result"]').text()).toContain(
      '취약점을 검사하는 중입니다',
    )
    wrapper.unmount()
  })

  it('RAG가 켜졌는데 결과가 없는 요청은 거버넌스 보안 검사 카드에서 다시 검사하게 한다', async () => {
    stubApi([
      {
        ...PENDING,
        trivyResult: { ...TRIVY_FAIL, status: 'PASS', findings: [] },
        approvalBlock: 'RAG_MISSING',
      },
    ])
    const wrapper = await mountReview()

    const rag = wrapper.find('[data-testid="rag-result"]')
    expect(rag.text()).toContain('기획서 보안 검사 결과가 없습니다')
    expect(rag.findAll('button').some((b) => b.text() === '보안 검사 다시 하기')).toBe(true)
    expect(wrapper.find('[data-testid="approval-block-reason"]').text()).toContain(
      '거버넌스 보안 검사 결과가 없어',
    )
  })
})
