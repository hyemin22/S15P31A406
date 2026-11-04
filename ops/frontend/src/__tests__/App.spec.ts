import { describe, it, expect, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import { createPinia } from 'pinia'

import App from '../App.vue'
import router, { leaveForPortalNotifications } from '../router'
import type * as serviceApi from '@/api/service'

// 운영 현황과 서비스 상세는 실제 API를 부르므로 응답을 바꿔 둡니다.
vi.mock('@/api/service', async (importOriginal) => ({
  ...(await importOriginal<typeof serviceApi>()),
  getOverviewSummary: vi.fn<typeof serviceApi.getOverviewSummary>(async () => ({
    total: 0,
    running: { count: 0, reviewing: 0 },
    unhealthy: { count: 0, unknown: 0 },
    inactive: 0,
    stopped: { count: 0, stopped: 0, archived: 0 },
    lifecycleHalted: { halted: false, gapDates: [] },
    checkedAt: '2026-10-19T14:02:00+09:00',
  })),
  getServiceList: vi.fn<typeof serviceApi.getServiceList>(async () => ({
    items: [],
    page: 1,
    totalCount: 0,
  })),
  getServiceDetail: vi.fn<typeof serviceApi.getServiceDetail>(async () => ({
    projectId: 1,
    name: '데이터 API',
    type: 'FE_BE',
    status: 'OPERATING',
    reviewing: false,
    owner: { memberId: 7, name: '박민수', employeeNo: 'A12345', department: null, retired: false },
    domain: 'data-api',
    repoUrl: null,
    template: { templateId: 2, name: 'fullstack' },
    lastAccessedAt: null,
    expiresAt: null,
    createdAt: null,
    environments: [
      {
        env: 'PROD',
        artifact: 'data-api:v1',
        health: 'UNHEALTHY',
        lastHealthyAt: null,
        url: 'https://data-api.gscode.co.kr',
        lastDeployedAt: null,
      },
    ],
    lifecycle: {
      stage: 'ACTIVE',
      enteredOn: null,
      nextStageOn: null,
      daysLeft: null,
      notifiedOn: null,
      respondUntil: null,
      backupTarget: 'SHARED_DB_TABLES',
      latestBackup: null,
      autoStopHalted: false,
    },
    currentOperation: null,
    lastOperation: null,
    allowedActions: [],
  })),
  getServiceHealth: vi.fn<typeof serviceApi.getServiceHealth>(async () => ({
    projectId: 1,
    type: 'FE_BE',
    appHealth: 'UNHEALTHY',
    environments: [],
  })),
  getServiceMetrics: vi.fn<typeof serviceApi.getServiceMetrics>(async () => ({
    env: 'PROD',
    range: '24h',
    limits: null,
    points: [],
    pods: [],
  })),
}))

async function mountAt(path: string) {
  // 운영 현황 밖의 화면은 들어갈 때 받아 오므로 이동이 끝날 때까지 기다립니다.
  await router.push(path)
  await router.isReady()
  const wrapper = mount(App, {
    global: { plugins: [router, createPinia()] },
  })
  await flushPromises()
  return wrapper
}

describe('App', () => {
  it('홈 경로에 들어오면 운영 현황 화면으로 이동한다', async () => {
    const wrapper = await mountAt('/')

    expect(router.currentRoute.value.name).toBe('service-list')
    expect(wrapper.find('h2').text()).toBe('운영 현황')
    expect(document.title).toBe('운영 현황 | GSCode 운영 관리')
  })

  it('서비스 상세 경로에서 서비스 이름과 상태를 보여준다', async () => {
    const wrapper = await mountAt('/services/1')

    expect(wrapper.find('h2').text()).toBe('데이터 API')
    expect(wrapper.text()).toContain('장애')
    expect(document.title).toBe('서비스 상세 | GSCode 운영 관리')
  })

  it('예전 비활성 서비스 경로는 운영 현황의 중단 목록으로 보낸다', async () => {
    const wrapper = await mountAt('/services/inactive')

    expect(router.currentRoute.value.name).toBe('service-list')
    expect(router.currentRoute.value.query).toEqual({ stage: 'STOPPED' })
    expect(wrapper.find('h2').text()).toBe('운영 현황')
  })

  it('알림 보내기 화면을 연다', async () => {
    const wrapper = await mountAt('/notifications/send')

    expect(router.currentRoute.value.name).toBe('notification-send')
    expect(wrapper.find('h2').text()).toBe('알림 보내기')
    expect(document.title).toBe('알림 보내기 | GSCode 운영 관리')
  })

  // 내 알림은 배포 포털로 옮겼습니다. 예전 주소 · 알림 링크가 깨지지 않게 옮겨 줍니다.
  it('포털 주소가 없으면 예전 내 알림 주소는 알림 보내기로 보낸다', async () => {
    vi.stubEnv('VITE_PORTAL_URL', '')
    await mountAt('/notifications')

    expect(router.currentRoute.value.name).toBe('notification-send')
    vi.unstubAllEnvs()
  })

  it('포털 주소가 있으면 예전 내 알림 주소는 배포 포털의 내 알림으로 옮긴다', () => {
    vi.stubEnv('VITE_PORTAL_URL', 'https://portal.example.invalid')
    const navigate = vi.fn<(url: string) => void>()

    expect(leaveForPortalNotifications(navigate)).toBe(false)
    expect(navigate).toHaveBeenCalledWith('https://portal.example.invalid/notifications')
    vi.unstubAllEnvs()
  })

  it('이름이 있는 화면은 모두 탭 제목을 정한다', () => {
    const missing = router
      .getRoutes()
      .filter((route) => route.name && !route.redirect && !route.meta.title)
      .map((route) => String(route.name))
    expect(missing).toEqual([])
  })
})
