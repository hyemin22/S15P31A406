import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { enableAutoUnmount, flushPromises, mount } from '@vue/test-utils'
import { createMemoryHistory, createRouter } from 'vue-router'
import InactiveServiceView from '@/views/InactiveServiceView.vue'
import { ApiError } from '@/api/client'
import type * as lifecycleApi from '@/api/lifecycle'
import {
  getCleanupList,
  getLifecycleEvents,
  type CleanupItem,
  type LifecycleEvent,
} from '@/api/lifecycle'

vi.mock('@/api/lifecycle', () => ({
  getCleanupList: vi.fn<typeof lifecycleApi.getCleanupList>(),
  getLifecycleEvents: vi.fn<typeof lifecycleApi.getLifecycleEvents>(),
}))

const OWNER = { memberId: 7, name: '박민수', employeeNo: 'A1', department: null, retired: false }

const URGENT: CleanupItem = {
  projectId: 12,
  name: 'Legacy API',
  type: 'FE_BE',
  environments: ['PROD'],
  owner: OWNER,
  enteredOn: '2026-10-06',
  notifiedOn: '2026-10-13',
  nextStageOn: '2026-10-20',
  daysLeft: 2,
  currentOperation: null,
  lastOperationFailed: true,
  autoStopHalted: false,
}

const WAITING: CleanupItem = {
  ...URGENT,
  projectId: 13,
  name: '주간 보고',
  notifiedOn: null,
  nextStageOn: null,
  daysLeft: null,
  lastOperationFailed: false,
  currentOperation: {
    operation: 'STOP',
    status: 'IN_PROGRESS',
    startedAt: '2026-10-19T14:02:11+09:00',
    actor: null,
  },
}

const EVENTS: LifecycleEvent[] = [
  {
    eventId: 2,
    type: 'STOP_FAILED',
    actor: { memberId: 1, name: '박관리' },
    detail: '백업하지 못했습니다',
    failedStep: 'BACKUP',
    backupKey: null,
    respondUntil: null,
    createdAt: '2026-10-19T00:31:12+09:00',
  },
  {
    eventId: 1,
    type: 'OWNER_NOTIFIED',
    actor: null,
    detail: null,
    failedStep: null,
    backupKey: null,
    respondUntil: '2026-10-20',
    createdAt: '2026-10-13T00:30:00+09:00',
  },
]

async function mountView(path = '/services/inactive') {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/services/inactive', name: 'inactive-services', component: InactiveServiceView },
      { path: '/services/:projectId', name: 'service-detail', component: InactiveServiceView },
      { path: '/services', name: 'service-list', component: InactiveServiceView },
    ],
  })
  await router.push(path)
  await router.isReady()
  const wrapper = mount(InactiveServiceView, { global: { plugins: [router] } })
  await flushPromises()
  return { wrapper, router }
}

enableAutoUnmount(afterEach)

describe('InactiveServiceView', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(getCleanupList).mockImplementation(async ({ stage, size }) =>
      size === 1
        ? { items: [], page: 1, totalCount: stage === 'INACTIVE' ? 2 : 0 }
        : { items: stage === 'INACTIVE' ? [URGENT, WAITING] : [], page: 1, totalCount: 0 },
    )
    vi.mocked(getLifecycleEvents).mockResolvedValue({ items: EVENTS, page: 1, totalCount: 2 })
  })

  it('단계별 앱 수와 비활성 목록을 보여준다', async () => {
    const { wrapper } = await mountView()

    expect(wrapper.findAll('[aria-pressed]').map((card) => card.text())).toEqual([
      '비활성 · 30일 미접속2',
      '중지 · 30일 뒤 폐기0',
      '폐기 · 90일 뒤 백업 삭제0',
    ])
    expect(wrapper.find('[aria-pressed="true"]').text()).toContain('비활성')
    expect(wrapper.find('[aria-pressed="true"]').text()).toContain('2')
    expect(wrapper.text()).toContain('Legacy API')
    expect(wrapper.text()).toContain('프론트엔드 + 백엔드')
    expect(wrapper.text()).toContain('PROD')
  })

  it('남은 일수가 3일 이하면 강조하고 직전 작업 실패를 표시한다', async () => {
    const { wrapper } = await mountView()

    const row = wrapper.findAll('tbody tr')[0]
    expect(row?.text()).toContain('2일 남음')
    expect(row?.find('.text-danger').text()).toBe('2일 남음')
    expect(row?.text()).toContain('실패')
  })

  it('알림 전인 앱은 알림 대기로, 진행 중 작업은 배지로 보여준다', async () => {
    const { wrapper } = await mountView()

    const row = wrapper.findAll('tbody tr')[1]
    expect(row?.text()).toContain('알림 대기')
    expect(row?.text()).toContain('중지 진행 중')
  })

  it('첫 앱의 처리 이력을 실패 단계와 수행자와 함께 보여준다', async () => {
    const { wrapper } = await mountView()

    expect(getLifecycleEvents).toHaveBeenCalledWith({ projectId: 12, page: 1, size: 20 })
    expect(wrapper.text()).toContain('Legacy API 처리 이력')
    expect(wrapper.text()).toContain('중지 실패')
    expect(wrapper.text()).toContain('실패 단계: 백업')
    expect(wrapper.text()).toContain('박관리')
    expect(wrapper.text()).toContain('시스템')
    expect(wrapper.text()).toContain('응답 기한 10.20')
  })

  it('작업 중인 앱에서 다른 앱을 고르면 작업이 끝난 것으로 보지 않아 목록을 다시 불러오지 않는다', async () => {
    const started: LifecycleEvent = {
      ...EVENTS[0]!,
      eventId: 9,
      type: 'STOP_STARTED',
      failedStep: null,
    }
    vi.mocked(getLifecycleEvents).mockImplementation(async ({ projectId }) => ({
      items: projectId === 12 ? [started] : EVENTS,
      page: 1,
      totalCount: 1,
    }))
    const { wrapper } = await mountView()
    vi.mocked(getCleanupList).mockClear()

    const other = wrapper.findAll('tbody tr').find((row) => row.text().includes('주간 보고'))
    await other?.trigger('click')
    await flushPromises()

    expect(getLifecycleEvents).toHaveBeenLastCalledWith({ projectId: 13, page: 1, size: 20 })
    expect(getCleanupList).not.toHaveBeenCalled()
  })

  it('고른 앱의 작업이 끝나면 목록과 단계별 개수를 다시 불러온다', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    try {
      const started: LifecycleEvent = {
        ...EVENTS[0]!,
        eventId: 9,
        type: 'STOP_STARTED',
        failedStep: null,
      }
      vi.mocked(getLifecycleEvents).mockResolvedValue({ items: [started], page: 1, totalCount: 1 })
      await mountView()
      vi.mocked(getCleanupList).mockClear()
      vi.mocked(getLifecycleEvents).mockResolvedValue({
        items: [{ ...started, eventId: 10, type: 'STOPPED' }, started],
        page: 1,
        totalCount: 2,
      })

      await vi.advanceTimersByTimeAsync(5000)
      await flushPromises()

      expect(getCleanupList).toHaveBeenCalledWith({ stage: 'INACTIVE', page: 1, size: 20 })
    } finally {
      vi.useRealTimers()
    }
  })

  it('단계 카드를 누르면 쿼리를 바꾸고 그 단계 목록을 불러온다', async () => {
    const { wrapper, router } = await mountView()

    const stopped = wrapper.findAll('[aria-pressed]').find((card) => card.text().includes('중지'))
    await stopped?.trigger('click')
    await flushPromises()

    expect(router.currentRoute.value.query.stage).toBe('STOPPED')
    expect(getCleanupList).toHaveBeenLastCalledWith({ stage: 'STOPPED', page: 1, size: 20 })
    expect(wrapper.text()).toContain('폐기 예정일')
    expect(wrapper.text()).toContain('해당 단계의 서비스가 없습니다.')
  })

  it('권한이 없으면 안내를 보여준다', async () => {
    vi.mocked(getCleanupList).mockRejectedValue(
      new ApiError(403, 'ERR-COMMON-03', '요청한 자원에 대한 접근 권한이 없습니다.'),
    )

    const { wrapper } = await mountView()

    expect(wrapper.find('[role="alert"]').text()).toBe('권한이 없습니다.')
  })
})
