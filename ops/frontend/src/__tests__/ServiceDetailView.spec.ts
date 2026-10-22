import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import ServiceDetailView from '@/views/ServiceDetailView.vue'
import { ApiError } from '@/api/client'
import type * as lifecycleApi from '@/api/lifecycle'
import { getLifecycleEvents, stopService, type LifecycleEvent } from '@/api/lifecycle'
import type * as serviceApi from '@/api/service'
import { getServiceDetail, type ServiceDetail } from '@/api/service'

vi.mock('@/api/service', () => ({
  getServiceDetail: vi.fn<typeof serviceApi.getServiceDetail>(),
}))

vi.mock('@/api/lifecycle', () => ({
  getLifecycleEvents: vi.fn<typeof lifecycleApi.getLifecycleEvents>(),
  stopService: vi.fn<typeof lifecycleApi.stopService>(),
}))

const DETAIL: ServiceDetail = {
  projectId: 12,
  name: '데이터 API',
  department: '법인영업팀',
  ownerName: '박민수',
  health: 'HEALTHY',
  cpuPercent: 10,
  memoryPercent: 20,
  errorCount24h: 0,
  dailyVisits: 5,
  lastAccessedAt: null,
  version: 'v1.0.0',
  domain: 'data-api.gscode.co.kr',
  weeklyUsers: 3,
  dailyVisitsLast7Days: [],
  recentErrors: [],
  resourceLimit: {
    cpuRequest: 0.25,
    cpuLimit: 0.5,
    memoryRequestMib: 256,
    memoryLimitMib: 512,
    replicas: 1,
  },
}

const STARTED: LifecycleEvent = {
  eventId: 1,
  type: 'STOP_STARTED',
  actor: { memberId: 1, name: '박관리' },
  detail: '사용 부서 요청',
  failedStep: null,
  backupKey: null,
  respondUntil: null,
  createdAt: '2026-10-19T14:02:11+09:00',
}

async function mountView() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/services/:projectId', name: 'service-detail', component: ServiceDetailView },
      { path: '/services', name: 'service-list', component: ServiceDetailView },
    ],
  })
  await router.push('/services/12')
  await router.isReady()
  const wrapper = mount(ServiceDetailView, {
    props: { projectId: 12 },
    global: { plugins: [router] },
    attachTo: document.body,
  })
  await flushPromises()
  return wrapper
}

/** 대화상자는 body로 옮겨 그려지므로 문서 전체에서 찾습니다. */
function buttonByText(text: string): HTMLButtonElement | undefined {
  return Array.from(document.querySelectorAll('button')).find(
    (button) => button.textContent?.trim() === text,
  )
}

async function openStopDialog() {
  buttonByText('서비스 중지')?.click()
  await flushPromises()
}

async function typeReason(reason: string) {
  const textarea = document.querySelector<HTMLTextAreaElement>('#stop-reason')
  if (!textarea) throw new Error('사유 입력칸이 없습니다')
  textarea.value = reason
  textarea.dispatchEvent(new Event('input'))
  await flushPromises()
}

enableAutoUnmount(afterEach)

describe('ServiceDetailView 서비스 중지', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(getServiceDetail).mockResolvedValue(DETAIL)
    vi.mocked(getLifecycleEvents).mockResolvedValue({ items: [], page: 1, totalCount: 0 })
  })

  it('사유 없이 중지하면 입력 안내를 보여주고 요청하지 않는다', async () => {
    await mountView()
    await openStopDialog()

    buttonByText('중지')?.click()
    await flushPromises()

    expect(document.body.textContent).toContain('중지 사유를 입력하세요.')
    expect(stopService).not.toHaveBeenCalled()
  })

  it('사유와 함께 중지하면 요청하고 처리 이력을 다시 불러온다', async () => {
    vi.mocked(stopService).mockResolvedValue({
      projectId: 12,
      operation: 'STOP',
      status: 'IN_PROGRESS',
      eventId: 1,
      startedAt: '2026-10-19T14:02:11+09:00',
    })
    const wrapper = await mountView()
    vi.mocked(getLifecycleEvents).mockResolvedValue({ items: [STARTED], page: 1, totalCount: 1 })
    await openStopDialog()
    await typeReason('  사용 부서 요청  ')

    buttonByText('중지')?.click()
    await flushPromises()

    expect(stopService).toHaveBeenCalledWith(12, '사용 부서 요청')
    expect(wrapper.text()).toContain('중지를 시작했습니다.')
    expect(wrapper.text()).toContain('작업 진행 중')
    expect(buttonByText('서비스 중지')?.disabled).toBe(true)
  })

  it('이미 다른 작업이 진행 중이면(409) 서버 메시지를 보여준다', async () => {
    vi.mocked(stopService).mockRejectedValue(
      new ApiError(409, 'ERR-SVC-01', '현재 상태에서 수행할 수 없는 작업입니다.'),
    )
    await mountView()
    await openStopDialog()
    await typeReason('사용 부서 요청')

    buttonByText('중지')?.click()
    await flushPromises()

    expect(document.body.textContent).toContain('현재 상태에서 수행할 수 없는 작업입니다.')
  })

  it('서버가 사유를 거절하면(400) 입력칸 아래에 이유를 보여준다', async () => {
    vi.mocked(stopService).mockRejectedValue(
      new ApiError(400, 'ERR-COMMON-01', '잘못된 요청입니다.', null, [
        { field: 'reason', reason: '크기가 0에서 500 사이여야 합니다' },
      ]),
    )
    await mountView()
    await openStopDialog()
    await typeReason('사용 부서 요청')

    buttonByText('중지')?.click()
    await flushPromises()

    expect(document.querySelector('#stop-reason-error')?.textContent).toContain(
      '크기가 0에서 500 사이여야 합니다',
    )
  })
})
