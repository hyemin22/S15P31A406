import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { disposeSession, getSession } from '@/auth/runtime'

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
    },
  ],
  status: 'PENDING',
  requestedAt: '2026-10-19T09:00:00+09:00',
  reviewer: null,
  reviewerComment: null,
  closedAt: null,
  serviceUrl: 'https://sales-dashboard.gscode.co.kr',
  devServiceUrl: 'https://sales-dashboard.dev.gscode.co.kr',
}

function jsonResponse(body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  })
}

const wrappers: VueWrapper[] = []
beforeEach(() => {
  disposeSession()
  vi.stubEnv('VITE_AUTH_BASE_URL', 'https://localhost:8082')
  Object.defineProperty(navigator, 'locks', {
    configurable: true,
    value: { request: (_name: string, action: () => Promise<void>) => action() },
  })
  const token = `h.${btoa(JSON.stringify({ sub: '42', roles: ['ADMIN'], exp: Math.floor(Date.now() / 1000) + 900 }))}.s`
  // 인증 서버(토큰 갱신·내 정보)와 승인 API(APR-01·02)를 주소로 나눠 응답합니다.
  vi.stubGlobal(
    'fetch',
    vi.fn<typeof fetch>(async (input) => {
      const url = String(input)
      if (url.includes('/api/v1/auth/')) {
        return jsonResponse({ data: { accessToken: token } })
      }
      if (url.endsWith('/api/v1/users/me')) {
        return jsonResponse({
          data: {
            memberId: 42,
            name: '테스트 관리자',
            email: 'admin@example.invalid',
            role: 'ADMIN',
          },
        })
      }
      if (url.startsWith('/api/v1/approvals?status=PENDING')) {
        return jsonResponse({ data: PENDING, page: 1, totalCount: PENDING.length })
      }
      if (url.startsWith('/api/v1/approvals?status=')) {
        return jsonResponse({ data: DECIDED, page: 1, totalCount: DECIDED.length })
      }
      if (url.includes('/api/v1/users?')) return jsonResponse({ data: [], page: 1, totalCount: 0 })
      return jsonResponse({ data: DETAIL })
    }),
  )
})
afterEach(() => {
  wrappers.splice(0).forEach((wrapper) => wrapper.unmount())
  disposeSession()
  vi.unstubAllGlobals()
  vi.unstubAllEnvs()
})

async function mountAt(path: string) {
  await router.push(path)
  await router.isReady()
  const wrapper = mount(App, {
    global: { plugins: [router, createPinia()] },
  })
  wrappers.push(wrapper)
  await flushPromises()
  return wrapper
}

describe('App', () => {
  it('홈 경로에 들어오면 회사 계정 로그인 화면으로 이동한다', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn<typeof fetch>().mockResolvedValue(new Response(null, { status: 401 })),
    )
    const wrapper = await mountAt('/')

    expect(router.currentRoute.value.name).toBe('auth')
    expect(wrapper.find('h1').text()).toBe('개발 · 배포 · 운영 플랫폼')
    expect(document.title).toBe('로그인 | GSCode 배포 포털')
    wrapper.unmount()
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
    expect(document.title).toBe('배포 승인 | GSCode 배포 포털')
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
  it.each(['/approvals', '/approvals/101'])(
    '개발자는 %s 주소를 직접 입력해도 접근할 수 없다',
    async (path) => {
      const session = getSession()
      session.initialized.value = true
      session.info.value = {
        memberId: '42',
        name: '테스트 현업자',
        email: 'developer@example.invalid',
        roles: ['DEVELOPER'],
        expiresAt: Date.now() + 900000,
      }
      const wrapper = await mountAt(path)
      expect(router.currentRoute.value.name).toBe('forbidden')
      expect(wrapper.text()).toContain('접근 권한이 없어요')
      // 접근 불가 화면은 오류 화면 제목 규칙을 따릅니다.
      expect(document.title).toBe('403 · 접근 권한이 없어요 | GSCode')
      expect(wrapper.find('tbody').exists()).toBe(false)
    },
  )

  it('승인 화면 이용 중 역할이 현업자로 바뀌면 접근 제한 화면으로 이동한다', async () => {
    await mountAt('/approvals')
    const session = getSession()
    session.info.value = { ...session.info.value!, roles: ['DEVELOPER'] }
    await flushPromises()
    expect(router.currentRoute.value.name).toBe('forbidden')
  })
  it('다른 탭의 로그인 확인 중에도 승인 상세와 작성한 의견을 유지한다', async () => {
    const peers = new Set<PeerChannel>()
    class PeerChannel extends EventTarget {
      constructor(_name: string) {
        super()
        peers.add(this)
      }
      postMessage(data: unknown) {
        for (const peer of peers) {
          if (peer !== this)
            queueMicrotask(() => peer.dispatchEvent(new MessageEvent('message', { data })))
        }
      }
      close() {
        peers.delete(this)
      }
    }
    vi.stubGlobal('BroadcastChannel', PeerChannel)
    const wrapper = await mountAt('/approvals/101')
    await wrapper.get('#review-comment').setValue('검토 중인 의견')
    const peer = new PeerChannel('gscode-auth')
    peer.postMessage('login')
    await flushPromises()
    expect(router.currentRoute.value.fullPath).toBe('/approvals/101')
    expect((wrapper.get('#review-comment').element as HTMLTextAreaElement).value).toBe(
      '검토 중인 의견',
    )
    expect(getSession().info.value?.memberId).toBe('42')
    peer.close()
  })
})
