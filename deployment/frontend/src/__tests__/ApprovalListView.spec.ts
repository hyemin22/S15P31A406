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

import type { ApprovalSummary } from '../api/approval'
import router from '../router'
import ApprovalListView from '../views/ApprovalListView.vue'

function summary(overrides: Partial<ApprovalSummary>): ApprovalSummary {
  return {
    publishRequestId: 101,
    projectId: 1,
    projectName: '판매량 대시보드',
    imageName: 'gscode/sales-dashboard:1.3.8',
    requester: { memberId: 11, name: '홍길동' },
    firstRelease: false,
    sameVersion: false,
    newDataSourceCount: 0,
    status: 'PENDING',
    requestedAt: new Date().toISOString(),
    reviewer: null,
    reviewerComment: null,
    closedAt: null,
    ...overrides,
  }
}

function jsonResponse(status: number, body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

/** 승인 대기(APR-01 status=PENDING)는 [pending]을, 처리 완료는 빈 목록을 돌려줍니다. */
function stubApi(pending: ApprovalSummary[]) {
  vi.stubGlobal(
    'fetch',
    vi.fn<typeof fetch>(async (input) => {
      const data = String(input).includes('status=PENDING&') ? pending : []
      return jsonResponse(200, { data, page: 1, totalCount: data.length })
    }),
  )
}

async function mountList() {
  await router.push('/approvals')
  const wrapper = mount(ApprovalListView, { global: { plugins: [router] } })
  await flushPromises()
  return wrapper
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe('ApprovalListView', () => {
  it('변경 열에 최초 배포 · 업데이트 · 같은 버전을 구분해 보여 준다', async () => {
    stubApi([
      summary({ publishRequestId: 1, projectName: '첫 앱', firstRelease: true }),
      summary({ publishRequestId: 2, projectName: '새 버전 앱' }),
      summary({
        publishRequestId: 3,
        projectName: '범위만 바꾼 앱',
        sameVersion: true,
        newDataSourceCount: 1,
      }),
    ])
    const wrapper = await mountList()

    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(3)
    expect(rows[0]!.text()).toContain('최초 배포')
    expect(rows[1]!.text()).toContain('업데이트')
    expect(rows[1]!.text()).not.toContain('같은 버전')
    expect(rows[2]!.text()).toContain('같은 버전')
    expect(rows[2]!.text()).not.toContain('업데이트')
    expect(rows[2]!.text()).toContain('데이터 +1')
  })
})
