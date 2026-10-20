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

import * as approvalApi from '../api/approval'
import router from '../router'
import ApprovalReviewView from '../views/ApprovalReviewView.vue'

// 다시 불러온 상세를 바꿔 끼울 수 있게, getApproval만 표본 데이터를 그대로 돌려주는 mock으로 감쌉니다.
vi.mock('../api/approval', async (importOriginal) => {
  const original = await importOriginal<typeof approvalApi>()
  return { ...original, getApproval: vi.fn<typeof original.getApproval>(original.getApproval) }
})

async function mountReview(publishRequestId: number) {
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

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('ApprovalReviewView', () => {
  it('의견 없이 반려하면 서버에 보내지 않고 의견을 적으라고 알린다', async () => {
    const fetchMock = vi.fn<typeof fetch>()
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountReview(101)

    await buttonByText(wrapper, '반려').trigger('click')

    expect(fetchMock).not.toHaveBeenCalled()
    expect(wrapper.find('[role=alert]').text()).toBe('보완 요청과 반려는 의견을 적어야 합니다.')
    expect(wrapper.find('textarea').attributes('aria-invalid')).toBe('true')
  })

  it('보완 요청은 의견을 사유로 보내고, 판정 결과를 보여준다', async () => {
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      jsonResponse(200, {
        data: {
          publishRequestId: 101,
          projectId: 1,
          status: 'CHANGE_REQUIRED',
          reviewer: { memberId: 2, name: '김승인' },
          reviewerComment: '캐시를 적용해 주세요.',
          closedAt: '2026-10-20T10:30:00+09:00',
        },
      }),
    )
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountReview(101)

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
    const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(
      jsonResponse(200, {
        data: {
          publishRequestId: 101,
          projectId: 1,
          status: 'APPROVED',
          reviewer: { memberId: 2, name: '김승인' },
          reviewerComment: null,
          closedAt: '2026-10-20T10:30:00+09:00',
        },
      }),
    )
    vi.stubGlobal('fetch', fetchMock)
    const wrapper = await mountReview(101)

    await buttonByText(wrapper, '승인').trigger('click')
    await flushPromises()

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/approvals/101/approve',
      expect.objectContaining({ body: '{}' }),
    )
    expect(wrapper.text()).toContain('의견 없음')
  })

  it('다른 승인자가 먼저 판정했으면(409) 상세를 다시 불러와 그 판정을 보여준다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>().mockResolvedValue(
        jsonResponse(409, {
          error: { code: 'ERR-APR-01', message: '이미 처리된 승인 요청입니다.', traceId: 't' },
        }),
      ),
    )
    const wrapper = await mountReview(101)
    const pending = await approvalApi.getApproval(101)
    vi.mocked(approvalApi.getApproval).mockResolvedValueOnce({
      ...pending!,
      status: 'APPROVED',
      reviewer: { memberId: 3, name: '이승인' },
      reviewerComment: null,
      closedAt: '2026-10-20T10:25:00+09:00',
    })

    await buttonByText(wrapper, '승인').trigger('click')
    await flushPromises()

    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(wrapper.text()).toContain('이승인 · 10.20 10:25')
    expect(wrapper.find('[role=status]').text()).toBe('이미 처리된 승인 요청입니다.')
  })

  it('그 밖의 서버 오류는 메시지를 보여주고 판정 칸을 남긴다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>().mockResolvedValue(
        jsonResponse(403, {
          error: { code: 'ERR-COMMON-03', message: '접근 권한이 없습니다.', traceId: 't' },
        }),
      ),
    )
    const wrapper = await mountReview(101)

    await buttonByText(wrapper, '승인').trigger('click')
    await flushPromises()

    expect(wrapper.find('[role=alert]').text()).toBe('접근 권한이 없습니다.')
    expect(wrapper.find('textarea').exists()).toBe(true)
  })

  it('처리가 끝난 요청은 판정 버튼 대신 결과를 보여준다', async () => {
    const wrapper = await mountReview(95)

    expect(wrapper.find('textarea').exists()).toBe(false)
    expect(wrapper.text()).toContain('보완 요청')
    expect(wrapper.text()).toContain('차량 번호가 그대로 보입니다')
    expect(wrapper.text()).not.toContain('확인용 주소 열기')
  })

  it('없는 요청이면 찾을 수 없다고 알린다', async () => {
    const wrapper = await mountReview(9999)

    expect(wrapper.find('h2').text()).toBe('요청을 찾을 수 없습니다')
  })
})
