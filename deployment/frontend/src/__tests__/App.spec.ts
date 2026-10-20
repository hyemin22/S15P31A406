import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia } from 'pinia'

import type { ApprovalDetail, ApprovalSummary } from '../api/approval'
import App from '../App.vue'
import router from '../router'

function summary(overrides: Partial<ApprovalSummary>): ApprovalSummary {
  return {
    publishRequestId: 101,
    projectId: 1,
    projectName: '판매량 대시보드',
    imageName: 'gscode/sales-dashboard:1.3.8',
    requester: { memberId: 11, name: '홍길동' },
    firstRelease: false,
    newDataSourceCount: 0,
    status: 'PENDING',
    requestedAt: '2026-10-19T09:00:00+09:00',
    reviewer: null,
    reviewerComment: null,
    closedAt: null,
    ...overrides,
  }
}

const PENDING: ApprovalSummary[] = [
  summary({
    publishRequestId: 102,
    projectName: '차량 비용 관리',
    imageName: 'gscode/car-cost:2.0.1',
    newDataSourceCount: 2,
  }),
  summary({ publishRequestId: 103, projectName: '출장비 정산', firstRelease: true }),
]

const DECIDED: ApprovalSummary[] = [
  summary({
    publishRequestId: 95,
    status: 'CHANGE_REQUIRED',
    reviewer: { memberId: 2, name: '김승인' },
    reviewerComment: '차량 번호가 그대로 보입니다.',
    closedAt: '2026-10-19T15:00:00+09:00',
  }),
]

const DETAIL: ApprovalDetail = {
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
      isNew: true,
      excluded: false,
    },
  ],
  status: 'PENDING',
  requestedAt: '2026-10-19T09:00:00+09:00',
  reviewer: null,
  reviewerComment: null,
  closedAt: null,
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  devServiceUrl: 'https://sales-dashboard-dev.gscode.co.kr',
}

function jsonResponse(body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

beforeEach(() => {
  vi.stubGlobal(
    'fetch',
    vi.fn<typeof fetch>(async (input) => {
      const url = String(input)
      if (url.startsWith('/api/v1/approvals?status=PENDING')) {
        return jsonResponse({ data: PENDING, page: 1, totalCount: PENDING.length })
      }
      if (url.startsWith('/api/v1/approvals?status=')) {
        return jsonResponse({ data: DECIDED, page: 1, totalCount: DECIDED.length })
      }
      return jsonResponse({ data: DETAIL })
    }),
  )
})

afterEach(() => {
  vi.unstubAllGlobals()
})

async function mountAt(path: string) {
  await router.push(path)
  await router.isReady()
  const wrapper = mount(App, {
    global: { plugins: [router, createPinia()] },
  })
  await flushPromises()
  return wrapper
}

describe('App', () => {
  it('홈 경로에 들어오면 배포 승인 화면으로 이동한다', async () => {
    const wrapper = await mountAt('/')

    expect(router.currentRoute.value.name).toBe('approval-list')
    expect(wrapper.find('h2').text()).toBe('배포 승인')
  })

  it('대기 탭은 승인 대기 중인 요청과 데이터 변경 건수를 보여준다', async () => {
    const wrapper = await mountAt('/approvals')

    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(2)
    expect(rows[0]?.text()).toContain('차량 비용 관리')
    expect(rows[0]?.text()).toContain('2.0.1')
    expect(rows[0]?.text()).toContain('업데이트')
    expect(rows[0]?.text()).toContain('데이터 +2')
    expect(rows[1]?.text()).toContain('최초 배포')
    expect(rows[1]?.text()).not.toContain('데이터 +')
    expect(rows[0]?.find('a').attributes('href')).toBe('/approvals/102')
  })

  it('처리 완료 탭은 판정과 의견을 보여준다', async () => {
    const wrapper = await mountAt('/approvals?tab=decided')

    const rows = wrapper.findAll('tbody tr')
    expect(rows).toHaveLength(1)
    expect(rows[0]?.text()).toContain('보완 요청')
    expect(rows[0]?.text()).toContain('차량 번호가 그대로 보입니다')
  })

  it('승인 검토 경로에서 요청 내용과 사용 데이터를 보여준다', async () => {
    const wrapper = await mountAt('/approvals/101')

    expect(router.currentRoute.value.name).toBe('approval-review')
    expect(wrapper.find('h2').text()).toBe('판매량 대시보드 1.3.8')
    expect(wrapper.text()).toContain('일별 판매 실적')
    expect(wrapper.text()).toContain('신규')
  })
})
